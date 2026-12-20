package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.domain.UserRepository;
import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Approval and visibility of names and outcomes within the volunteer community. */
@Service
public class CommunityOutcomeService {
    // A contribution-backed, case-scoped decision is required. The admission fact review itself is excluded.
    private static final String ELIGIBLE_REVIEW = """
            r.status = 'PASSED' AND d.decision = 'PASS' AND p.status = 'ACCEPTED'
            AND p.case_version_id = r.case_version_id AND p.kind = r.kind
            AND p.direction_key = r.direction_key AND p.revision = r.revision
            AND p.source_contribution_id IS NOT NULL AND r.scope = 'CASE' AND p.scope = 'CASE'
            AND p.target_ref = CONCAT('case_version:', r.case_version_id)
            AND NOT EXISTS (SELECT 1 FROM community_review_context ctx
                WHERE ctx.review_id=r.id AND ctx.publication_status='BLOCKED')
            AND (r.kind = 'FACT' OR EXISTS (
                SELECT 1 FROM review_item fact
                JOIN review_decision fd ON fd.review_id = fact.id AND fd.decision = 'PASS'
                JOIN material_proposal fp ON fp.id = fact.proposal_id AND fp.status = 'ACCEPTED'
                WHERE fact.case_version_id = r.case_version_id AND fact.kind = 'FACT'
                  AND fact.scope = 'CASE' AND fact.status = 'PASSED'
                  AND (p.required_fact_version_id IS NULL OR p.required_fact_version_id = fact.case_version_id)
            ))
            """;

    private final JdbcTemplate jdbc;
    private final CommunityRepository community;
    private final SubmissionAccess access;
    private final UserRepository users;
    private final CommunityConfig.ReviewClock clock;

    public CommunityOutcomeService(JdbcTemplate jdbc, CommunityRepository community, SubmissionAccess access,
                                   UserRepository users, CommunityConfig.ReviewClock clock) {
        this.jdbc = jdbc;
        this.community = community;
        this.access = access;
        this.users = users;
        this.clock = clock;
    }

    public record Outcome(String reviewId, String title) {}
    public record OutcomeGroup(String topicId, String title, List<Outcome> outcomes) {}

    @Transactional(readOnly = true)
    public List<OutcomeGroup> groups(Account account) {
        access.account(account, false, true);
        return jdbc.query("""
                SELECT cc.topic_id, cc.approved_title, o.review_id, o.approved_title AS outcome_title
                FROM community_case cc
                LEFT JOIN (
                    community_case_outcome o
                    JOIN review_item r ON r.id = o.review_id AND r.proposal_id = o.proposal_id
                        AND r.case_version_id = o.case_version_id AND r.frozen_hash = o.frozen_hash
                    JOIN material_proposal p ON p.id = r.proposal_id
                    JOIN review_decision d ON d.review_id = r.id
                ) ON o.topic_id = cc.topic_id AND o.case_version_id = cc.source_version_id
                    AND o.state = 'ACTIVE' AND %s
                WHERE cc.status = 'VISIBLE' AND cc.approved_title_version_id = cc.source_version_id
                    AND cc.approved_title IS NOT NULL
                ORDER BY cc.admitted_at DESC, cc.id DESC, o.approved_at DESC, o.review_id DESC
                """.formatted(ELIGIBLE_REVIEW), CommunityOutcomeService::readGroups);
    }

    private static List<OutcomeGroup> readGroups(ResultSet rows) throws SQLException {
        Map<String, OutcomeGroup> groups = new LinkedHashMap<>();
        while (rows.next()) {
            String topicId = rows.getString("topic_id");
            String title = rows.getString("approved_title");
            var group = groups.computeIfAbsent(topicId, id -> new OutcomeGroup(id, title, new ArrayList<>()));
            String reviewId = rows.getString("review_id");
            if (reviewId != null) {
                group.outcomes().add(new Outcome(reviewId, rows.getString("outcome_title")));
            }
        }
        return List.copyOf(groups.values());
    }

    @Transactional
    public void approveTitle(Account account, String topicId, String versionId, String title) {
        long actor = admin(account);
        long topic = CommunityService.parseId(topicId);
        long version = CommunityService.parseId(versionId);
        String approved = approvedTitle(title);
        community.lockTopic(topic);
        int changed = jdbc.update("""
                UPDATE community_case SET approved_title = ?, approved_title_version_id = source_version_id
                WHERE topic_id = ? AND source_version_id = ? AND status = 'VISIBLE'
                """, approved, topic, version);
        if (changed == 0) throw ApiException.notFound();
        audit(actor, "COMMUNITY_TITLE_APPROVED", "case_version:" + version, "TITLE", "APPROVED", clock.now());
    }

    @Transactional
    public void retain(Account account, String topicId, String reviewId, String frozenHash, String title) {
        long actor = admin(account);
        long topic = CommunityService.parseId(topicId);
        long review = CommunityService.parseId(reviewId);
        if (frozenHash == null || !frozenHash.matches("[0-9a-f]{64}")) {
            throw new ApiException(422, "VALIDATION_FAILED", "评议对象哈希无效");
        }
        String approved = approvedTitle(title);
        community.lockTopic(topic);
        Instant now = clock.now();
        int changed = jdbc.update("""
                INSERT INTO community_case_outcome
                    (review_id, proposal_id, topic_id, case_version_id, frozen_hash, approved_title,
                     state, approved_by, approved_at)
                SELECT r.id, p.id, cc.topic_id, r.case_version_id, r.frozen_hash, ?, 'ACTIVE', ?, ?
                FROM community_case cc
                JOIN review_item r ON r.case_version_id = cc.source_version_id
                JOIN material_proposal p ON p.id = r.proposal_id
                JOIN review_decision d ON d.review_id = r.id
                LEFT JOIN community_case_outcome prior ON prior.proposal_id = p.id
                WHERE cc.topic_id = ? AND cc.status = 'VISIBLE'
                    AND cc.approved_title_version_id = cc.source_version_id AND cc.approved_title IS NOT NULL
                    AND r.id = ? AND r.frozen_hash = ? AND %s
                    AND prior.proposal_id IS NULL
                """.formatted(ELIGIBLE_REVIEW), approved, actor, now, topic, review, frozenHash);
        if (changed == 0) {
            throw new ApiException(409, "STATE_CONFLICT", "该固定评议或案例名称尚未获准，或该结果已有保留记录");
        }
        audit(actor, "COMMUNITY_OUTCOME_RETAINED", "review:" + review, "UNRETAINED", "ACTIVE", now);
    }

    @Transactional
    public void withdraw(Account account, String topicId, String reviewId) {
        long actor = admin(account);
        long topic = CommunityService.parseId(topicId);
        long review = CommunityService.parseId(reviewId);
        community.lockTopic(topic);
        Instant now = clock.now();
        int changed = jdbc.update("""
                UPDATE community_case_outcome SET state = 'WITHDRAWN', withdrawn_at = ?
                WHERE topic_id = ? AND review_id = ? AND state = 'ACTIVE'
                """, now, topic, review);
        if (changed == 0) throw ApiException.notFound();
        audit(actor, "COMMUNITY_OUTCOME_WITHDRAWN", "review:" + review, "ACTIVE", "WITHDRAWN", now);
    }

    private long admin(Account account) {
        if (account == null || account.role() != UserRole.ADMIN) {
            throw new ApiException(403, "FORBIDDEN", "需要管理员权限");
        }
        long id = CommunityService.parseId(account.id());
        return users.findById(id)
                .filter(user -> user.getRole() == UserRole.ADMIN && user.getUsername().equals(account.username()))
                .orElseThrow(() -> new ApiException(401, "UNAUTHENTICATED", "账户信息已变更，请重新登录"))
                .getId();
    }

    private static String approvedTitle(String title) {
        String value = title == null ? "" : title.strip();
        var sanitized = CommunityRedactor.sanitize(value);
        if (!sanitized.safe() || !value.equals(sanitized.text()) || value.codePointCount(0, value.length()) > 120
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(422, "VALIDATION_FAILED", "请提供 1 至 120 字的已脱敏公开名称");
        }
        return value;
    }

    private void audit(long actor, String action, String reference, String before, String after, Instant now) {
        community.insertAudit(actor, "ADMIN", action, reference, before, after,
                "社区公开展示决定", UUID.randomUUID().toString(), now);
    }
}
