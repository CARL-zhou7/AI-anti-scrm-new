package com.aiscam.antiscam.community;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** All SQL for the frozen community case, comments, likes, contributions and admission bookkeeping. */
@Repository
public class CommunityRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public CommunityRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public record TopicRow(long id, long authorId, String category, Long currentDraftId, String status) {}

    public record Candidate(long topicId, long versionId) {}

    public record CheckSnapshot(String contentVerdict, Integer stars) {
        public boolean admissible() {
            return "PASS".equals(contentVerdict) && stars != null && stars >= 3;
        }
    }

    public record RawEvidence(long id, String type, String quote, String locator) {}

    public record AdmittedCase(long id, long topicId, long sourceVersionId, long authorId, String category,
                               String text, int stars, boolean unsourced, List<CommunityViews.Source> sources,
                               Instant admittedAt) {}

    public record CommentRow(long id, long topicId, long authorId, String authorUsername, String body,
                             String status, Instant createdAt, Integer durationMs) {
        public boolean visible() {
            return "VISIBLE".equals(status);
        }
    }

    public record ContributionRow(long id, long topicId, long caseVersionId, long baseVersionId, long authorId,
                                  String body, List<String> sourceRefs, Long sourceCommentId, String status,
                                  Long jobId, String errorCode, Instant createdAt, Instant updatedAt) {}

    public record Receipt(byte[] hash, String resultRef) {}

    public record ContributionHistoryRow(long id, long authorId, long versionId, String body, String status,
                                         String jobStatus, String errorCode, List<String> reviewIds, Instant createdAt) {}

    public record PendingContributionRow(ContributionRow contribution, String authorName, String category,
                                         String caseTitle, String caseText, List<CommunityViews.Source> sources,
                                         String jobStatus) {}

    public record MetricRow(long topicId, long versionId, String category, String title, Instant admittedAt, int voters7d,
                            int comments7d, int supplements7d, int likeCount7d, Instant lastDiscussionAt) {}

    public Optional<TopicRow> topic(long topicId) {
        return jdbc.query("""
                SELECT id, author_id, category, current_draft_id, status FROM case_topic WHERE id = ?
                """, (rs, n) -> new TopicRow(rs.getLong("id"), rs.getLong("author_id"), rs.getString("category"),
                rs.getObject("current_draft_id", Long.class), rs.getString("status")), topicId).stream().findFirst();
    }

    /** Serializes admission of one topic: the row lock also de-duplicates the one-time blocked audit. */
    public void lockTopic(long topicId) {
        jdbc.queryForList("SELECT id FROM case_topic WHERE id = ? FOR UPDATE", topicId);
    }

    public Optional<CheckSnapshot> latestChecks(long versionId) {
        return jdbc.query("""
                SELECT c.verdict AS content_verdict, s.stars AS stars
                FROM case_version v
                LEFT JOIN case_check c ON c.id = (SELECT MAX(id) FROM case_check
                    WHERE version_id = v.id AND kind = 'CONTENT')
                LEFT JOIN case_check s ON s.id = (SELECT MAX(id) FROM case_check
                    WHERE version_id = v.id AND kind = 'COMPLETENESS')
                WHERE v.id = ?
                """, (rs, n) -> new CheckSnapshot(rs.getString("content_verdict"),
                rs.getObject("stars", Integer.class)), versionId).stream().findFirst();
    }

    public String privateText(long versionId) {
        return jdbc.queryForObject("SELECT private_text FROM case_version WHERE id = ?", String.class, versionId);
    }

    public List<RawEvidence> evidence(long versionId) {
        return jdbc.query("""
                SELECT id, source_type, locator, private_quote FROM case_evidence
                WHERE version_id = ? AND status = 'ACTIVE' ORDER BY id
                """, (rs, n) -> new RawEvidence(rs.getLong("id"), rs.getString("source_type"),
                rs.getString("private_quote"), rs.getString("locator")), versionId);
    }

    /**
     * Current effective revisions that pass content and reach three stars. Sources are optional: an unsourced
     * revision can be admitted when its redacted projection is safe, and keeps the unsourced marker.
     */
    public List<Candidate> admissionCandidates(int limit) {
        return jdbc.query("""
                SELECT t.id AS topic_id, t.current_draft_id AS version_id
                FROM case_topic t
                JOIN case_check c ON c.id = (SELECT MAX(id) FROM case_check
                    WHERE version_id = t.current_draft_id AND kind = 'CONTENT') AND c.verdict = 'PASS'
                JOIN case_check s ON s.id = (SELECT MAX(id) FROM case_check
                    WHERE version_id = t.current_draft_id AND kind = 'COMPLETENESS') AND s.stars >= 3
                WHERE t.current_draft_id IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM community_case cc WHERE cc.topic_id = t.id)
                  AND NOT EXISTS (SELECT 1 FROM audit_event a WHERE a.action = 'COMMUNITY_ADMISSION_BLOCKED'
                      AND a.object_ref = CONCAT('case_version:', t.current_draft_id))
                ORDER BY t.id LIMIT ?
                """, (rs, n) -> new Candidate(rs.getLong("topic_id"), rs.getLong("version_id")), limit);
    }

    /** Current drafts that qualify but cannot replace an already frozen admitted version. */
    public List<Candidate> deferredRevisionCandidates(int limit) {
        return jdbc.query("""
                SELECT t.id AS topic_id, t.current_draft_id AS version_id
                FROM case_topic t
                JOIN community_case cc ON cc.topic_id = t.id
                JOIN case_check c ON c.id = (SELECT MAX(id) FROM case_check
                    WHERE version_id = t.current_draft_id AND kind = 'CONTENT') AND c.verdict = 'PASS'
                JOIN case_check s ON s.id = (SELECT MAX(id) FROM case_check
                    WHERE version_id = t.current_draft_id AND kind = 'COMPLETENESS') AND s.stars >= 3
                WHERE t.current_draft_id IS NOT NULL AND cc.source_version_id <> t.current_draft_id
                  AND NOT EXISTS (SELECT 1 FROM audit_event a WHERE a.action = 'COMMUNITY_REVISION_DEFERRED'
                      AND a.object_ref = CONCAT('case_version:', t.current_draft_id))
                ORDER BY t.id LIMIT ?
                """, (rs, n) -> new Candidate(rs.getLong("topic_id"), rs.getLong("version_id")), limit);
    }

    public boolean blockedAudit(long versionId) {
        return auditExists("COMMUNITY_ADMISSION_BLOCKED", "case_version:" + versionId);
    }

    public boolean auditExists(String action, String objectRef) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_event WHERE action = ? AND object_ref = ?
                """, Integer.class, action, objectRef);
        return count != null && count > 0;
    }

    public Optional<Long> admittedVersion(long topicId) {
        return jdbc.query("SELECT source_version_id FROM community_case WHERE topic_id = ?",
                (rs, n) -> rs.getLong(1), topicId).stream().findFirst();
    }

    public boolean admittedVersionExists(long caseVersionId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_case WHERE source_version_id = ?", Integer.class, caseVersionId);
        return count != null && count > 0;
    }

    public int insertAdmittedCase(long topicId, long versionId, long authorId, String category, String text,
                                  int stars, boolean unsourced, List<CommunityViews.Source> sources, Instant admittedAt) {
        try {
            return jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("""
                        INSERT INTO community_case (topic_id, source_version_id, author_id, category, redacted_text,
                            redacted_sources, stars, unsourced, redaction_policy, status, admitted_at, created_at)
                        VALUES (?, ?, ?, ?, ?, CAST(? AS JSON), ?, ?, ?, 'VISIBLE', ?, ?)
                        """, Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, topicId);
                ps.setLong(2, versionId);
                ps.setLong(3, authorId);
                ps.setString(4, category);
                ps.setString(5, text);
                ps.setString(6, json(sources));
                ps.setInt(7, stars);
                ps.setBoolean(8, unsourced);
                ps.setString(9, CommunityRedactor.POLICY);
                ps.setObject(10, admittedAt);
                ps.setObject(11, admittedAt);
                return ps;
            });
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            return 0;
        }
    }

    public void insertAudit(Long actorId, String actorKind, String action, String objectRef, String beforeRef,
                            String afterRef, String reason, String requestId, Instant now) {
        jdbc.update("""
                INSERT INTO audit_event (actor_id, actor_kind, action, object_ref, before_ref, after_ref, reason,
                    request_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, actorId, actorKind, action, objectRef, beforeRef, afterRef, reason, requestId, now);
    }

    public Optional<AdmittedCase> admittedByTopic(long topicId) {
        return queryAdmitted("WHERE cc.topic_id = ? AND cc.status = 'VISIBLE'", topicId);
    }

    public Optional<AdmittedCase> admittedByVersion(long versionId) {
        return queryAdmitted("WHERE cc.source_version_id = ? AND cc.status = 'VISIBLE'", versionId);
    }

    private Optional<AdmittedCase> queryAdmitted(String where, Object arg) {
        List<AdmittedCase> rows = jdbc.query("""
                SELECT cc.id, cc.topic_id, cc.source_version_id, cc.author_id, cc.category, cc.redacted_text,
                       cc.stars, cc.unsourced, cc.redacted_sources, cc.admitted_at
                FROM community_case cc %s
                """.formatted(where), (rs, n) -> new AdmittedCase(rs.getLong("id"), rs.getLong("topic_id"),
                rs.getLong("source_version_id"), rs.getLong("author_id"), rs.getString("category"),
                rs.getString("redacted_text"), rs.getInt("stars"), rs.getBoolean("unsourced"),
                sources(rs.getString("redacted_sources")), instant(rs, "admitted_at")), arg);
        return rows.stream().findFirst();
    }

    public List<AdmittedCase> feed(String category, Instant before, long beforeId, int size) {
        return feed(category, null, "ALL", 0, before, beforeId, size);
    }

    public List<String> visibleCaseTypes() {
        return jdbc.queryForList("SELECT DISTINCT " + CATEGORY_LABEL
                + " AS label FROM community_case cc WHERE cc.status='VISIBLE' ORDER BY label", String.class);
    }

    private static final String CATEGORY_LABEL = """
            CASE cc.category WHEN 'TASK_REBATE' THEN '刷单返利诈骗'
                WHEN 'FAKE_INVESTMENT' THEN '虚假投资理财诈骗'
                WHEN 'IMPERSONATION_LOAN' THEN '冒充亲友借款诈骗' ELSE cc.category END
            """;

    public List<AdmittedCase> feed(String category, String search, String filter, long viewer, Instant before, long beforeId, int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT cc.id, cc.topic_id, cc.source_version_id, cc.author_id, cc.category, cc.redacted_text,
                       cc.stars, cc.unsourced, cc.redacted_sources, cc.admitted_at
                FROM community_case cc WHERE cc.status = 'VISIBLE'
                """);
        if (category != null) {
            sql.append(" AND (cc.category=? OR ").append(CATEGORY_LABEL).append("=?)");
            args.add(category);
            args.add(category);
        }
        if (search != null && !search.isBlank()) {
            sql.append("""
                     AND (LOCATE(LOWER(?), LOWER(COALESCE(cc.approved_title,
                    """ + CATEGORY_LABEL + """
                            )))>0
                        OR LOCATE(LOWER(?), LOWER(COALESCE((SELECT r.text FROM community_branch b JOIN community_revision r
                            ON r.id=b.head_revision_id WHERE b.main_topic_id=cc.topic_id), cc.redacted_text)))>0)
                    """);
            args.add(search);
            args.add(search);
        }
        switch (filter) {
            case "NEEDS_WORK" -> sql.append(" AND (cc.unsourced=1 OR cc.stars<4)");
            case "TO_VOTE" -> {
                sql.append("""
                         AND EXISTS (SELECT 1 FROM review_item r WHERE r.case_version_id=cc.source_version_id
                           AND r.status='OPEN' AND NOT EXISTS(SELECT 1 FROM review_vote v
                               WHERE v.review_id=r.id AND v.voter_id=?))
                        """);
                args.add(viewer);
            }
            case "PARTICIPATED" -> {
                sql.append("""
                         AND (cc.author_id=? OR EXISTS (SELECT 1 FROM community_contribution c WHERE c.topic_id=cc.topic_id AND c.author_id=?)
                           OR EXISTS (SELECT 1 FROM community_comment c WHERE c.topic_id=cc.topic_id AND c.author_id=?)
                           OR EXISTS (SELECT 1 FROM review_vote v JOIN review_item r ON r.id=v.review_id
                               WHERE r.case_version_id=cc.source_version_id AND v.voter_id=? AND v.invalidated_at IS NULL))
                        """);
                for (int i=0; i<4; i++) args.add(viewer);
            }
            default -> { }
        }
        if (before != null) {
            sql.append(" AND (cc.admitted_at < ? OR (cc.admitted_at = ? AND cc.id < ?))");
            args.add(before);
            args.add(before);
            args.add(beforeId);
        }
        sql.append(" ORDER BY cc.admitted_at DESC, cc.id DESC LIMIT ?");
        args.add(size);
        return jdbc.query(sql.toString(), (rs, n) -> new AdmittedCase(rs.getLong("id"), rs.getLong("topic_id"),
                rs.getLong("source_version_id"), rs.getLong("author_id"), rs.getString("category"),
                rs.getString("redacted_text"), rs.getInt("stars"), rs.getBoolean("unsourced"),
                sources(rs.getString("redacted_sources")), instant(rs, "admitted_at")), args.toArray());
    }

    public CommunityViews.CardStats cardStats(long topic, long version) {
        return jdbc.queryForObject("""
                SELECT cc.approved_title,
                    (SELECT COUNT(*) FROM (SELECT author_id AS user_id FROM community_comment WHERE topic_id=? AND status='VISIBLE'
                        UNION SELECT author_id FROM community_contribution WHERE topic_id=? AND status='SUCCEEDED'
                        UNION SELECT v.voter_id FROM review_vote v JOIN review_item i ON i.id=v.review_id
                            WHERE i.case_version_id=? AND v.invalidated_at IS NULL) members) participants,
                    (SELECT COUNT(*) FROM community_comment WHERE topic_id=? AND status='VISIBLE') comments,
                    (SELECT COUNT(*) FROM community_contribution WHERE topic_id=? AND status='SUCCEEDED') proposals,
                    (SELECT COUNT(*) FROM community_branch WHERE topic_id=? AND parent_revision_id IS NOT NULL) branches,
                    (SELECT COUNT(*) FROM community_branch b JOIN community_revision r ON r.branch_id=b.id
                         JOIN community_review_binding w ON w.review_id=r.review_id
                         WHERE b.topic_id=? AND b.status='ACTIVE' AND w.application_status='APPLIED'
                         AND JSON_LENGTH(r.modes_json)>0) adaptations,
                    COALESCE((SELECT MAX(r.created_at) FROM community_revision r JOIN community_branch b ON b.id=r.branch_id
                         WHERE b.topic_id=?), cc.admitted_at) updated_at
                FROM community_case cc WHERE cc.topic_id=?
                """, (rs,n) -> new CommunityViews.CardStats(rs.getString("approved_title"), rs.getInt("participants"),
                rs.getInt("comments"), rs.getInt("proposals"), rs.getInt("branches"), rs.getInt("adaptations"),
                instant(rs,"updated_at")), topic,topic,version,topic,topic,topic,topic,topic,topic);
    }

    public List<CommunityViews.AdminEntry> adminRecords(String section, String search, int limit) {
        String query = switch (section) {
            case "cases" -> """
                    SELECT c.topic_id AS id,c.topic_id,
                        COALESCE(IF(c.approved_title_version_id=c.source_version_id,c.approved_title,NULL),c.category) title,
                        c.status,c.redacted_text detail,c.admitted_at at
                    FROM community_case c
                    """;
            case "proposals" -> """
                    SELECT p.id,p.topic_id,COALESCE(m.metadata_json->>'$.title',CONCAT('修改提议 ',p.id)) title,
                        p.status,CONCAT('提交者：',u.username,'\n','建议内容：',p.body,
                        IF(COALESCE(a.reason,'')='','',CONCAT('\n处理说明：',a.reason))) detail,p.created_at at
                    FROM community_contribution p JOIN sys_user u ON u.id=p.author_id
                    LEFT JOIN community_contribution_context m ON m.contribution_id=p.id
                    LEFT JOIN community_contribution_assessment a ON a.contribution_id=p.id
                    """;
            case "reviews" -> """
                    SELECT r.id,c.topic_id,CONCAT(COALESCE(w.action,r.kind),' · ',r.min_percent,'%') title,
                        r.status,CONCAT('评议作用：',r.effect,
                        IF(COALESCE(ctx.candidate_text,'')='','',CONCAT('\n候选内容：',ctx.candidate_text))) detail,
                        r.opened_at at FROM review_item r
                    JOIN community_case c ON c.source_version_id=r.case_version_id
                    LEFT JOIN community_review_binding w ON w.review_id=r.id
                    LEFT JOIN community_review_context ctx ON ctx.review_id=r.id
                    """;
            case "branches" -> """
                    SELECT b.id,b.topic_id,b.name title,b.status,
                        CONCAT('分支说明：',COALESCE(b.reason,'')) detail,b.created_at at FROM community_branch b
                    """;
            default -> throw new IllegalArgumentException("Unknown community section");
        };
        return jdbc.query("""
                SELECT records.*,
                    COALESCE(IF(cc.approved_title_version_id=cc.source_version_id,cc.approved_title,NULL),cc.category,'') case_title
                FROM (
                """ + query + """
                ) records LEFT JOIN community_case cc ON cc.topic_id=records.topic_id
                WHERE LOCATE(LOWER(?), LOWER(records.title))>0
                   OR LOCATE(LOWER(?), LOWER(COALESCE(cc.approved_title,
                """ + CATEGORY_LABEL + """
                            ,'')))>0
                ORDER BY records.at DESC,records.id DESC LIMIT ?
                """,
                (rs,n) -> new CommunityViews.AdminEntry(rs.getString("id"),rs.getString("topic_id"),
                        rs.getString("title"),rs.getString("status"),rs.getString("detail"),instant(rs,"at"),
                        rs.getString("case_title")), search, search, limit);
    }

    public long insertComment(long topicId, long authorId, String body, String status, Instant now) {
        return insertComment(topicId, authorId, body, status, now, null);
    }

    public long insertComment(long topicId, long authorId, String body, String status, Instant now, Long proposal) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO community_comment (topic_id, author_id, body, status, created_at, contribution_id)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, topicId);
            ps.setLong(2, authorId);
            ps.setString(3, body);
            ps.setString(4, status);
            ps.setObject(5, now);
            ps.setObject(6, proposal);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public Optional<CommentRow> comment(long commentId) {
        return jdbc.query(COMMENT_SELECT + " WHERE c.id = ?", CommunityRepository::mapComment, commentId)
                .stream().findFirst();
    }

    public void saveCommentVoice(long commentId, int durationMs, byte[] wav) {
        jdbc.update("UPDATE community_comment SET voice_duration_ms = ?, voice_wav = ? WHERE id = ?",
                durationMs, wav, commentId);
    }

    public Optional<byte[]> commentVoice(long topicId, long commentId) {
        return jdbc.query("""
                SELECT voice_wav FROM community_comment
                WHERE topic_id = ? AND id = ? AND contribution_id IS NULL AND status = 'VISIBLE'
                  AND voice_duration_ms IS NOT NULL
                """, (rs, n) -> rs.getBytes("voice_wav"), topicId, commentId).stream().findFirst();
    }

    /** Discussion tab order: newest first, paged backwards with a (createdAt, id) before-cursor. */
    public List<CommentRow> comments(long topicId, Instant before, long beforeId, int size) {
        return comments(topicId, before, beforeId, size, null);
    }

    public List<CommentRow> comments(long topicId, Instant before, long beforeId, int size, Long proposal) {
        if (before == null) {
            return jdbc.query(COMMENT_SELECT + """
                    WHERE c.topic_id = ? AND c.contribution_id <=> ? AND c.status <> 'HIDDEN'
                    ORDER BY c.created_at DESC, c.id DESC LIMIT ?
                    """, CommunityRepository::mapComment, topicId, proposal, size);
        }
        return jdbc.query(COMMENT_SELECT + """
                WHERE c.topic_id = ? AND c.contribution_id <=> ? AND c.status <> 'HIDDEN'
                  AND (c.created_at < ? OR (c.created_at = ? AND c.id < ?))
                ORDER BY c.created_at DESC, c.id DESC LIMIT ?
                """, CommunityRepository::mapComment, topicId, proposal, before, before, beforeId, size);
    }

    private static final String COMMENT_SELECT = """
            SELECT c.id, c.topic_id, c.author_id, u.username, c.body, c.status, c.created_at, c.voice_duration_ms
            FROM community_comment c JOIN sys_user u ON u.id = c.author_id
            """;

    private static CommentRow mapComment(ResultSet rs, int rowNum) throws SQLException {
        return new CommentRow(rs.getLong("id"), rs.getLong("topic_id"), rs.getLong("author_id"),
                rs.getString("username"), rs.getString("body"), rs.getString("status"),
                instant(rs, "created_at"), rs.getObject("voice_duration_ms", Integer.class));
    }

    /** Visible-comment total for the case home, independent of the current discussion page. */
    public int commentCount(long topicId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_comment WHERE topic_id = ? AND status = 'VISIBLE'",
                Integer.class, topicId);
        return count == null ? 0 : count;
    }

    public int likeCount(long topicId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_like WHERE topic_id = ?", Integer.class, topicId);
        return count == null ? 0 : count;
    }

    public boolean liked(long topicId, long userId) {
        return likeExists(topicId, userId);
    }

    public boolean likeExists(long topicId, long userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_like WHERE topic_id = ? AND user_id = ?",
                Integer.class, topicId, userId);
        return count != null && count > 0;
    }

    public void insertLike(long topicId, long userId, Instant now) {
        jdbc.update("INSERT IGNORE INTO community_like (topic_id, user_id, created_at) VALUES (?, ?, ?)",
                topicId, userId, now);
    }

    public void deleteLike(long topicId, long userId) {
        jdbc.update("DELETE FROM community_like WHERE topic_id = ? AND user_id = ?", topicId, userId);
    }

    public long insertContribution(long topicId, long caseVersionId, long baseVersionId, long authorId, String body,
                                   List<String> sourceRefs, Long sourceCommentId, Instant now) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO community_contribution (topic_id, case_version_id, base_version_id, author_id, body,
                        source_refs, source_comment_id, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, CAST(? AS JSON), ?, 'QUEUED', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, topicId);
            ps.setLong(2, caseVersionId);
            ps.setLong(3, baseVersionId);
            ps.setLong(4, authorId);
            ps.setString(5, body);
            ps.setString(6, json(sourceRefs));
            ps.setObject(7, sourceCommentId);
            ps.setObject(8, now);
            ps.setObject(9, now);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    @SuppressWarnings("unchecked")
    public Optional<ContributionRow> contribution(long id) {
        return jdbc.query("""
                SELECT id, topic_id, case_version_id, base_version_id, author_id, body, source_refs,
                       source_comment_id, status, job_id, error_code, created_at, updated_at
                FROM community_contribution WHERE id = ?
                """, (rs, n) -> new ContributionRow(rs.getLong("id"), rs.getLong("topic_id"),
                rs.getLong("case_version_id"), rs.getLong("base_version_id"), rs.getLong("author_id"),
                rs.getString("body"), readRefs(rs.getString("source_refs")),
                rs.getObject("source_comment_id", Long.class), rs.getString("status"),
                rs.getObject("job_id", Long.class), rs.getString("error_code"),
                instant(rs, "created_at"), instant(rs, "updated_at")),
                id).stream().findFirst();
    }

    public Optional<ContributionRow> contributionByComment(long sourceCommentId) {
        return jdbc.query("SELECT id FROM community_contribution WHERE source_comment_id = ?",
                (rs, n) -> rs.getLong(1), sourceCommentId).stream().findFirst().flatMap(this::contribution);
    }

    public List<ContributionHistoryRow> contributions(long topicId, Instant before, long beforeId, int size) {
        List<Object> args = new ArrayList<>();
        args.add(topicId);
        String sql = """
                SELECT c.id, c.author_id, c.case_version_id, c.body, c.status, c.error_code, c.created_at,
                       j.status AS job_status,
                       (SELECT JSON_ARRAYAGG(CAST(r.id AS CHAR)) FROM material_proposal p
                        JOIN review_item r ON r.proposal_id = p.id AND r.case_version_id = c.case_version_id
                        WHERE p.source_contribution_id = c.id) AS review_ids
                FROM community_contribution c LEFT JOIN domain_job j ON j.id = c.job_id
                WHERE c.topic_id = ?
                """;
        if (before != null) {
            sql += " AND (c.created_at < ? OR (c.created_at = ? AND c.id < ?))";
            args.add(before);
            args.add(before);
            args.add(beforeId);
        }
        sql += " ORDER BY c.created_at DESC, c.id DESC LIMIT ?";
        args.add(size);
        return jdbc.query(sql, (rs, n) -> new ContributionHistoryRow(rs.getLong("id"), rs.getLong("author_id"),
                rs.getLong("case_version_id"), rs.getString("body"), rs.getString("status"),
                rs.getString("job_status"), rs.getString("error_code"),
                rs.getString("review_ids") == null ? List.of() : readRefs(rs.getString("review_ids")),
                instant(rs, "created_at")), args.toArray());
    }

    public void updateContribution(long id, String status, String errorCode, Long jobId, Instant now) {
        jdbc.update("""
                UPDATE community_contribution SET status = ?, error_code = ?, job_id = COALESCE(?, job_id),
                    updated_at = ? WHERE id = ?
                """, status, errorCode, jobId, now, id);
    }

    public ContributionHistoryRow contributionDetails(long id) {
        return jdbc.queryForObject("""
                SELECT c.*,j.status AS job_status FROM community_contribution c
                LEFT JOIN domain_job j ON j.id=c.job_id WHERE c.id=?
                """, (rs,n) -> new ContributionHistoryRow(rs.getLong("id"), rs.getLong("author_id"),
                rs.getLong("case_version_id"), rs.getString("body"), rs.getString("status"),
                rs.getString("job_status"), rs.getString("error_code"), List.of(), instant(rs,"created_at")), id);
    }

    public Optional<Receipt> receipt(String actorScope, String operation, String requestKey) {
        return jdbc.query("""
                SELECT request_hash, result_ref FROM command_receipt
                WHERE actor_scope = ? AND operation = ? AND request_key = ?
                """, (rs, n) -> new Receipt(rs.getBytes("request_hash"), rs.getString("result_ref")),
                actorScope, operation, requestKey).stream().findFirst();
    }

    public void insertReceipt(String actorScope, String operation, String requestKey, byte[] hash,
                              String resultRef, Instant now) {
        jdbc.update("""
                INSERT INTO command_receipt (actor_scope, operation, request_key, request_hash, result_ref,
                    created_at) VALUES (?, ?, ?, ?, ?, ?)
                """, actorScope, operation, requestKey, hash, resultRef, now);
    }

    public long insertJob(String kind, String businessKey, String payloadRef, Instant now) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO domain_job (kind, business_key, payload_ref, status, attempts, run_after,
                        lease_generation, created_at, updated_at)
                    VALUES (?, ?, ?, 'QUEUED', 0, ?, 0, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, kind);
            ps.setString(2, businessKey);
            ps.setString(3, payloadRef);
            ps.setObject(4, now);
            ps.setObject(5, now);
            ps.setObject(6, now);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public Optional<Long> jobId(String kind, String businessKey) {
        return jdbc.query("SELECT id FROM domain_job WHERE kind = ? AND business_key = ?",
                (rs, n) -> rs.getLong(1), kind, businessKey).stream().findFirst();
    }

    /**
     * One row per visible admitted case with the three ranking metrics plus likes for display. The caller computes
     * board-wide maxima over this full result, never over a filtered or paged subset.
     */
    public List<MetricRow> rankingMetrics(Instant from, Instant to) {
        return jdbc.query("""
                SELECT cc.topic_id, cc.source_version_id, cc.category, cc.admitted_at,
                  cc.approved_title AS title,
                  (SELECT COUNT(DISTINCT rv.voter_id) FROM review_vote rv
                      JOIN review_item r ON r.id = rv.review_id
                      WHERE r.case_version_id = cc.source_version_id AND rv.invalidated_at IS NULL
                        AND rv.cast_at BETWEEN ? AND ?) AS voters_7d,
                  (SELECT COUNT(*) FROM community_comment cm
                      WHERE cm.topic_id = cc.topic_id AND cm.status = 'VISIBLE'
                        AND cm.created_at BETWEEN ? AND ?) AS comments_7d,
                  (SELECT COUNT(DISTINCT mp.source_contribution_id) FROM material_proposal mp
                      WHERE mp.case_version_id = cc.source_version_id AND mp.status = 'ACCEPTED'
                        AND mp.source_contribution_id IS NOT NULL
                        AND EXISTS (SELECT 1 FROM review_item item JOIN review_decision d ON d.review_id=item.id
                            LEFT JOIN community_review_binding w ON w.review_id=item.id
                            LEFT JOIN community_branch b ON b.id=COALESCE(w.draft_branch_id,w.branch_id)
                            WHERE item.proposal_id=mp.id AND d.decided_at BETWEEN ? AND ?
                              AND (w.review_id IS NULL OR (w.action='AMEND' AND w.application_status='APPLIED'
                                    AND b.status='ACTIVE')))) AS supplements_7d,
                  (SELECT COUNT(*) FROM community_like cl
                      WHERE cl.topic_id = cc.topic_id AND cl.created_at BETWEEN ? AND ?) AS likes_7d,
                  (SELECT MAX(cm2.created_at) FROM community_comment cm2
                      WHERE cm2.topic_id = cc.topic_id AND cm2.status = 'VISIBLE') AS last_discussion_at
                FROM community_case cc
                WHERE cc.status = 'VISIBLE'
                  AND EXISTS (SELECT 1 FROM community_branch b WHERE b.main_topic_id=cc.topic_id AND b.status='ACTIVE')
                """, (rs, n) -> new MetricRow(rs.getLong("topic_id"), rs.getLong("source_version_id"),
                rs.getString("category"), rs.getString("title"), instant(rs, "admitted_at"),
                rs.getInt("voters_7d"), rs.getInt("comments_7d"), rs.getInt("supplements_7d"),
                rs.getInt("likes_7d"), instant(rs, "last_discussion_at")),
                from, to, from, to, from, to, from, to);
    }

    /**
     * Contributions whose AI merge job gave up, plus contributions whose input could not be proven safe and were
     * therefore never sent to the model: both stay traceable for an admin without exposing the original text.
     */
    public List<PendingContributionRow> pendingContributions(int size) {
        return jdbc.query("""
                SELECT cc.id, cc.topic_id, cc.case_version_id, cc.base_version_id, cc.author_id, cc.body,
                       cc.source_refs, cc.source_comment_id, cc.status, cc.job_id, cc.error_code,
                       cc.created_at, cc.updated_at, u.username AS author_name, t.category,
                       COALESCE(IF(c.approved_title_version_id=c.source_version_id,c.approved_title,NULL),t.category)
                           AS case_title,
                       COALESCE(rev.text,c.redacted_text) AS case_text, c.redacted_sources AS case_sources, j.status AS job_status
                FROM community_contribution cc LEFT JOIN domain_job j ON j.id = cc.job_id
                JOIN sys_user u ON u.id = cc.author_id
                JOIN case_topic t ON t.id = cc.topic_id
                LEFT JOIN community_case c ON c.source_version_id = cc.case_version_id
                LEFT JOIN community_contribution_context ctx ON ctx.contribution_id=cc.id
                LEFT JOIN community_revision rev ON rev.id=ctx.base_revision_id
                WHERE cc.status <> 'SUCCEEDED' AND (j.status = 'FAILED' OR cc.job_id IS NULL OR j.id IS NULL
                    OR cc.error_code='CONTENT_REVIEW_REQUIRED')
                ORDER BY cc.updated_at DESC, cc.id DESC LIMIT ?
                """, (rs, n) -> new PendingContributionRow(contributionRow(rs, n), rs.getString("author_name"),
                rs.getString("category"), rs.getString("case_title"), rs.getString("case_text"),
                rs.getString("case_sources") == null ? List.of() : sources(rs.getString("case_sources")),
                rs.getString("job_status")), size);
    }

    public String processingNote(long contributionId) {
        return jdbc.query("SELECT reason FROM community_contribution_assessment WHERE contribution_id=?",
                (rs,n) -> CommunityRedactor.display(rs.getString(1)), contributionId).stream().findFirst().orElse(null);
    }

    public CommunityViews.PublicationView publicationView(long versionId) {
        return jdbc.query("""
                SELECT r.review_id,r.text,r.created_at FROM community_case c
                JOIN community_branch b ON b.main_topic_id=c.topic_id AND b.status='ACTIVE'
                JOIN community_revision r ON r.id=b.head_revision_id
                WHERE c.source_version_id=? AND r.text<>c.redacted_text
                """, (rs,n) -> new CommunityViews.PublicationView(rs.getString(1), CommunityRedactor.display(rs.getString(2)),
                rs.getTimestamp(3).toInstant()), versionId).stream().findFirst().orElse(null);
    }

    public boolean reopenJob(long jobId, Instant now) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', run_after = ?, last_error_code = NULL, attempts = 0,
                    lease_generation = lease_generation + 1, updated_at = ?
                WHERE id = ? AND status = 'FAILED'
                """, now, now, jobId) == 1;
    }

    public boolean isAdmin(long userId, String username) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM sys_user WHERE id=? AND username=? AND role='ADMIN')",
                Boolean.class, userId, username));
    }

    public void lockContribution(long contributionId) {
        jdbc.queryForList("SELECT id FROM community_contribution WHERE id=? FOR UPDATE", contributionId);
    }

    public boolean releaseModeration(long contributionId, long jobId, long actor, String reason, Instant now) {
        int changed = jdbc.update("""
                UPDATE domain_job SET status='QUEUED',run_after=?,last_error_code=NULL,attempts=0,
                lease_generation=lease_generation+1,updated_at=? WHERE id=? AND status='SUCCEEDED'
                """, now, now, jobId);
        if (changed != 1) return false;
        jdbc.update("""
                UPDATE community_contribution_assessment SET code='CONTENT_APPROVED',reason=?,
                moderation_approved_by=?,moderation_reviewed_at=? WHERE contribution_id=?
                """, reason, actor, now, contributionId);
        updateContribution(contributionId,"QUEUED",null,null,now);
        return true;
    }

    public void rejectModeration(long contributionId, String reason, Instant now) {
        jdbc.update("UPDATE community_contribution_assessment SET code='CONTENT_REJECTED',reason=?,moderation_reviewed_at=? WHERE contribution_id=?",
                reason, now, contributionId);
        updateContribution(contributionId,"FAILED","CONTENT_REJECTED",null,now);
    }

    private ContributionRow contributionRow(ResultSet rs, int n) throws SQLException {
        return new ContributionRow(rs.getLong("id"), rs.getLong("topic_id"), rs.getLong("case_version_id"),
                rs.getLong("base_version_id"), rs.getLong("author_id"), rs.getString("body"),
                readRefs(rs.getString("source_refs")), rs.getObject("source_comment_id", Long.class),
                rs.getString("status"), rs.getObject("job_id", Long.class), rs.getString("error_code"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private List<CommunityViews.Source> sources(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<CommunityViews.Source>>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("stored community sources are not valid JSON", ex);
        }
    }

    private List<String> readRefs(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("stored contribution source refs are not valid JSON", ex);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize community JSON", ex);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        java.sql.Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
