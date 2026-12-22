package com.aiscam.antiscam.community;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** Durable candidate snapshots, member inbox and the vote-gated community publication. */
@Repository
public class CommunityWorkflowRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public CommunityWorkflowRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public record Context(String candidateText, ContributionMergeModel.Assessment assessment, String publicationStatus) {}
    public record Publication(long reviewId, String text) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Notice(String noticeId, String topicId, String reviewId, String kind, boolean read, Instant createdAt,
                         String caseTitle, String caseCategory) {}
    public record Branch(String branchId, String topicId, String name, String reason, String status,
                         String parentRevisionId, String parentBranchId, String headRevisionId, String watchRevisionId,
                         String reverseRevisionId) {}
    public record Revision(String revisionId, String branchId, String topicId, int revisionNo, String parentRevisionId,
                           String baseRevisionId, String reviewId, String text, String summary, Instant createdAt,
                           List<String> contributionIds, List<String> authors, List<String> availableModes,
                           List<String> assessedModes, List<String> missing) {}
    public record ProposalData(String intent, String title, String category, String selection, String editedText,
                               String reason, String revisesId, String sourceRevisionId, List<String> jointIds,
                               List<CommunityViews.Source> sources, String rechecksKind) {}
    public record Proposal(long branchId, Long baseRevisionId, Long draftBranchId, ProposalData data) {}
    public record Binding(String action, long branchId, Long baseRevisionId, Long draftBranchId,
                          String baseText, String status, Long resultRevisionId, Long revalidatesReviewId) {}

    public void lockTopic(long topic) {
        jdbc.queryForList("SELECT id FROM case_topic WHERE id=? FOR UPDATE", topic);
    }

    public long createBranch(long topic, Long parent, String name, String reason, long author, Instant now) {
        return insert("""
                INSERT INTO community_branch(topic_id,parent_revision_id,name,reason,created_by,created_at)
                VALUES(?,?,?,?,?,?)
                """, topic, parent, name, reason, author, now);
    }

    public List<Branch> branches(long topic, Long before, int limit) {
        return jdbc.query("""
                SELECT b.*, parent.branch_id AS parent_branch_id,
                  (SELECT MAX(r.id) FROM community_revision r JOIN community_review_binding w ON w.result_revision_id=r.id
                    WHERE r.branch_id=b.id AND w.application_status='APPLIED' AND b.status='ACTIVE'
                      AND JSON_CONTAINS(r.modes_json, '"WATCH"')) watch_id,
                  (SELECT MAX(r.id) FROM community_revision r JOIN community_review_binding w ON w.result_revision_id=r.id
                    WHERE r.branch_id=b.id AND w.application_status='APPLIED' AND b.status='ACTIVE'
                      AND JSON_CONTAINS(r.modes_json, '"REVERSE"')) reverse_id
                FROM community_branch b LEFT JOIN community_revision parent ON parent.id=b.parent_revision_id
                WHERE b.topic_id=? AND b.id>? ORDER BY b.id LIMIT ?
                """, (rs,n) -> new Branch(rs.getString("id"), rs.getString("topic_id"), rs.getString("name"),
                rs.getString("reason"), rs.getString("status"), rs.getString("parent_revision_id"),
                rs.getString("parent_branch_id"), rs.getString("head_revision_id"), rs.getString("watch_id"), rs.getString("reverse_id")),
                topic, before == null ? 0L : before, limit);
    }

    public Branch branch(long id) {
        var topic = jdbc.query("SELECT topic_id FROM community_branch WHERE id=?", (rs,n) -> rs.getLong(1), id);
        if (topic.isEmpty()) return null;
        return branches(topic.getFirst(), id - 1, 1).getFirst();
    }

    public Branch main(long topic) {
        var ids = jdbc.query("SELECT id FROM community_branch WHERE main_topic_id=?", (rs,n) -> rs.getLong(1), topic);
        return ids.isEmpty() ? null : branch(ids.getFirst());
    }

    public List<Revision> revisions(long branch, Long before, int limit) {
        return jdbc.query("""
                SELECT r.*,b.topic_id,(SELECT COUNT(*) FROM community_revision earlier
                  WHERE earlier.branch_id=r.branch_id AND earlier.id<=r.id) AS revision_no, i.proposal_id
                FROM community_revision r JOIN community_branch b ON b.id=r.branch_id
                JOIN review_item i ON i.id=r.review_id
                WHERE r.branch_id=? AND r.id<? ORDER BY r.id DESC LIMIT ?
                """, this::readRevision, branch, before == null ? Long.MAX_VALUE : before, limit);
    }

    public Revision revision(long id) {
        var ids = jdbc.query("SELECT branch_id FROM community_revision WHERE id=?", (rs,n) -> rs.getLong(1), id);
        return ids.isEmpty() ? null : revisions(ids.getFirst(), id + 1, 1).getFirst();
    }

    private Revision readRevision(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        List<String> modes = strings(rs.getString("modes_json"));
        long proposal = rs.getLong("proposal_id");
        List<String> authors = jdbc.query("""
                SELECT DISTINCT u.username FROM proposal_contribution pc
                JOIN community_contribution c ON c.id=pc.contribution_id JOIN sys_user u ON u.id=c.author_id
                WHERE pc.proposal_id=? ORDER BY u.username
                """, (row,i) -> row.getString(1), proposal);
        List<String> missing = new java.util.ArrayList<>();
        if (!modes.contains("WATCH")) missing.add("观看演绎待适配");
        if (!modes.contains("REVERSE")) missing.add("反向演绎待适配");
        return new Revision(rs.getString("id"), rs.getString("branch_id"), rs.getString("topic_id"),
                rs.getInt("revision_no"), rs.getString("parent_revision_id"), rs.getString("base_revision_id"),
                rs.getString("review_id"), rs.getString("text"), rs.getString("summary"),
                rs.getTimestamp("created_at").toInstant(), contributionIds(proposal), authors, modes, modes, missing);
    }

    public void saveProposal(long id, long branch, Long base, Long draft, ProposalData data) {
        jdbc.update("""
                INSERT INTO community_contribution_context(contribution_id,branch_id,base_revision_id,draft_branch_id,metadata_json)
                VALUES(?,?,?,?,CAST(? AS JSON))
                """, id, branch, base, draft, json(data));
    }

    public Proposal proposal(long id) {
        return jdbc.query("SELECT * FROM community_contribution_context WHERE contribution_id=?", (rs,n) ->
                new Proposal(rs.getLong("branch_id"), rs.getObject("base_revision_id", Long.class),
                        rs.getObject("draft_branch_id", Long.class), read(rs.getString("metadata_json"), ProposalData.class)), id)
                .stream().findFirst().orElse(null);
    }

    public void setDraftBranch(long contribution, long branch) {
        jdbc.update("UPDATE community_contribution_context SET draft_branch_id=? WHERE contribution_id=?", branch, contribution);
    }

    public void bind(long review, String action, long branch, Long base, Long draft, String text) {
        jdbc.update("""
                INSERT INTO community_review_binding(review_id,action,branch_id,base_revision_id,draft_branch_id,base_text)
                VALUES(?,?,?,?,?,?)
                """, review, action, branch, base, draft, text);
    }

    public Binding binding(long review) {
        return jdbc.query("SELECT * FROM community_review_binding WHERE review_id=?", (rs,n) ->
                new Binding(rs.getString("action"), rs.getLong("branch_id"), rs.getObject("base_revision_id", Long.class),
                        rs.getObject("draft_branch_id", Long.class), rs.getString("base_text"),
                        rs.getString("application_status"), rs.getObject("result_revision_id", Long.class),
                        rs.getObject("revalidates_review_id", Long.class)), review)
                .stream().findFirst().orElse(null);
    }

    public boolean canSettle(Binding binding) {
        return binding == null || binding.revalidatesReviewId() != null || !"AMEND".equals(binding.action())
                || "ACTIVE".equals(branch(binding.branchId()).status());
    }

    public boolean initialRejected(long branch) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM community_review_binding w JOIN review_item r ON r.id=w.review_id
                              WHERE w.branch_id=? AND w.action='INITIAL' AND r.status='REJECTED')
                """, Boolean.class, branch));
    }

    public void linkContributions(long proposal, long original, List<String> others) {
        jdbc.update("INSERT INTO proposal_contribution VALUES (?,?)", proposal, original);
        for (String other : others) {
            jdbc.update("INSERT IGNORE INTO proposal_contribution VALUES (?,?)", proposal, Long.parseLong(other));
        }
    }

    public List<String> contributionIds(long proposal) {
        return jdbc.query("""
                SELECT contribution_id FROM proposal_contribution WHERE proposal_id=?
                UNION SELECT source_contribution_id FROM material_proposal WHERE id=? AND source_contribution_id IS NOT NULL
                ORDER BY 1
                """, (rs,n) -> rs.getString(1), proposal, proposal);
    }

    public Long sourceContributionId(long proposal) {
        return jdbc.queryForObject("SELECT source_contribution_id FROM material_proposal WHERE id=?", Long.class, proposal);
    }

    public List<String> reviewIds(long contribution) {
        return jdbc.query("""
                SELECT r.id FROM review_item r JOIN material_proposal p ON p.id=r.proposal_id
                WHERE p.source_contribution_id=? OR EXISTS (SELECT 1 FROM proposal_contribution c
                    WHERE c.proposal_id=p.id AND c.contribution_id=?)
                ORDER BY r.id DESC
                """, (rs,n) -> rs.getString(1), contribution, contribution);
    }

    public Long duplicate(long branch, Long base, ContributionMergeModel.Draft draft) {
        return jdbc.query("""
                SELECT p.source_contribution_id FROM community_review_binding w
                JOIN review_item r ON r.id=w.review_id
                JOIN material_proposal p ON p.id=r.proposal_id
                JOIN community_review_context c ON c.review_id=r.id
                WHERE w.action='AMEND' AND w.branch_id=? AND w.base_revision_id <=> ?
                  AND r.kind=? AND r.direction_key=? AND r.status='OPEN' AND c.candidate_text=?
                  AND r.evidence_json=CAST(? AS JSON) AND c.report_json=CAST(? AS JSON)
                ORDER BY r.id LIMIT 1
                """, (rs,n) -> rs.getLong(1), branch, base, draft.kind(), draft.directionKey(), draft.mergedText(),
                json(draft.evidence()), json(draft.assessment())).stream().findFirst().orElse(null);
    }

    public void linkRelated(long contribution, long existing) {
        jdbc.update("INSERT IGNORE INTO community_proposal_relation VALUES(?,?)", contribution, existing);
    }

    public Long overlappingAdaptation(long branch, Long base, long contribution, String baseText, String candidate) {
        record Alternative(long contribution, String text) {}
        return jdbc.query("""
                SELECT p.source_contribution_id,ctx.candidate_text FROM community_review_binding w
                JOIN review_item r ON r.id=w.review_id JOIN material_proposal p ON p.id=r.proposal_id
                JOIN community_review_context ctx ON ctx.review_id=r.id
                WHERE w.action='AMEND' AND w.branch_id=? AND w.base_revision_id <=> ?
                    AND r.kind='ADAPTATION' AND r.status='OPEN' AND p.source_contribution_id<>? AND ctx.candidate_text<>?
                ORDER BY r.id DESC LIMIT 10
                """, (rs,n) -> new Alternative(rs.getLong(1),rs.getString(2)), branch,base,contribution,candidate).stream()
                .filter(other -> CommunityRevisionPatch.apply(baseText,candidate,other.text()) == null
                        && CommunityRevisionPatch.apply(baseText,other.text(),candidate) == null)
                .map(Alternative::contribution).findFirst().orElse(null);
    }

    public List<String> relatedIds(long contribution) {
        return jdbc.query("SELECT related_id FROM community_proposal_relation WHERE contribution_id=? ORDER BY related_id",
                (rs,n) -> rs.getString(1), contribution);
    }

    public void applyDecision(ReviewRepository.ReviewRow review, Binding binding, boolean passed,
                              List<String> modes, Instant now) {
        long topic = jdbc.queryForObject("SELECT topic_id FROM case_version WHERE id=?", Long.class, review.caseVersionId());
        lockTopic(topic);
        if (!passed || !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM community_case WHERE topic_id=? AND status='VISIBLE')
                """, Boolean.class, topic))) {
            markApplication(review.id(), "NOT_APPLICABLE", null);
            notifyParticipants(topic, review, "SETTLED", now);
            return;
        }
        if (binding.revalidatesReviewId() != null) {
            restoreApplied(review, binding, topic, now);
            return;
        }
        Branch target = branch(binding.draftBranchId() == null ? binding.branchId() : binding.draftBranchId());
        Long headId = target.headRevisionId() == null ? null : Long.valueOf(target.headRevisionId());
        Long parent = "FORK".equals(binding.action()) ? binding.baseRevisionId() : headId;
        Context context = context(review.id());
        String candidate = "INITIAL".equals(binding.action()) && context.candidateText() == null
                ? binding.baseText() : context.candidateText();
        Revision head = headId == null ? null : revision(headId);
        if ("FORK".equals(binding.action()) && !"ACTIVE".equals(branch(binding.branchId()).status())) {
            candidate = null;
        }
        if ("AMEND".equals(binding.action())) {
            if (head == null || !"ACTIVE".equals(target.status())) {
                candidate = null;
            } else if (!Objects.equals(headId, binding.baseRevisionId())) {
                candidate = "FACT".equals(review.kind()) && context.assessment().disputes().isEmpty()
                        ? CommunityRevisionPatch.apply(binding.baseText(), candidate, head.text()) : null;
            }
        } else if (headId != null || !"DRAFT".equals(target.status())) {
            candidate = null;
        }
        if (candidate == null) {
            markApplication(review.id(), "REVIEW_REQUIRED", null);
            jdbc.update("UPDATE community_review_context SET publication_status='BLOCKED' WHERE review_id=?", review.id());
            notifyParticipants(topic, review, "BASE_CHANGED", now);
            return;
        }
        publishRevision(review.id(), Long.parseLong(target.branchId()), parent, binding.baseRevisionId(), candidate,
                "INITIAL".equals(binding.action()) ? "初始案例确认" : context.assessment().summary(), modes, now);
        notifyParticipants(topic, review, "SETTLED", now);
        notifyCaseMembers(topic, review.id(), "PUBLISHED", now);
    }

    private void publishRevision(long reviewId, long branchId, Long parent, Long base,
                                 String text, String summary, List<String> modes, Instant now) {
        long revision = insert("""
                INSERT INTO community_revision(branch_id,parent_revision_id,base_revision_id,review_id,text,summary,modes_json,created_at)
                VALUES(?,?,?,?,?,?,CAST(? AS JSON),?)
                """, branchId, parent, base, reviewId, text, summary, json(modes), now);
        jdbc.update("UPDATE community_branch SET head_revision_id=?,status='ACTIVE' WHERE id=?", revision, branchId);
        markApplication(reviewId, "APPLIED", revision);
        jdbc.update("UPDATE community_review_context SET publication_status='PUBLISHED' WHERE review_id=?", reviewId);
    }

    private void markApplication(long review, String status, Long revision) {
        jdbc.update("UPDATE community_review_binding SET application_status=?,result_revision_id=? WHERE review_id=?", status, revision, review);
    }

    public Binding suspendApplied(ReviewRepository.ReviewRow review, Instant now) {
        var binding = binding(review.id());
        if (binding == null || !"APPLIED".equals(binding.status()) || binding.resultRevisionId() == null) return null;
        long topic = jdbc.queryForObject("SELECT topic_id FROM case_version WHERE id=?", Long.class, review.caseVersionId());
        lockTopic(topic);
        jdbc.update("""
                WITH RECURSIVE dependent(id) AS (
                    SELECT id FROM community_revision WHERE id=?
                    UNION ALL SELECT r.id FROM community_revision r JOIN dependent d ON r.parent_revision_id=d.id
                )
                UPDATE community_branch b JOIN dependent d ON b.head_revision_id=d.id
                SET b.status='SUSPENDED'
                """, binding.resultRevisionId());
        markApplication(review.id(), "REVIEW_REQUIRED", binding.resultRevisionId());
        jdbc.update("UPDATE community_review_context SET publication_status='BLOCKED' WHERE review_id=?", review.id());
        notifyParticipants(topic, review, "BASE_CHANGED", now);
        return binding;
    }

    public void linkRevalidation(long review, long prior) {
        jdbc.update("UPDATE community_review_binding SET revalidates_review_id=? WHERE review_id=?", prior, review);
    }

    private void restoreApplied(ReviewRepository.ReviewRow review, Binding binding, long topic, Instant now) {
        var original = binding(binding.revalidatesReviewId());
        markApplication(review.id(), "APPLIED", original.resultRevisionId());
        markApplication(binding.revalidatesReviewId(), "NOT_APPLICABLE", original.resultRevisionId());
        jdbc.update("UPDATE community_review_context SET publication_status='PUBLISHED' WHERE review_id=?", review.id());
        jdbc.update("""
                WITH RECURSIVE ancestors(branch_id,revision_id,parent_id) AS (
                    SELECT b.id,r.id,r.parent_revision_id FROM community_branch b
                    JOIN community_revision r ON r.id=b.head_revision_id WHERE b.topic_id=? AND b.status='SUSPENDED'
                    UNION ALL SELECT a.branch_id,r.id,r.parent_revision_id FROM ancestors a
                    JOIN community_revision r ON r.id=a.parent_id
                ), blocked AS (
                    SELECT DISTINCT a.branch_id FROM ancestors a JOIN community_review_binding w
                        ON w.result_revision_id=a.revision_id AND w.application_status='REVIEW_REQUIRED'
                    LEFT JOIN community_review_binding replacement ON replacement.revalidates_review_id=w.review_id
                        AND replacement.application_status='APPLIED'
                    WHERE replacement.review_id IS NULL
                )
                UPDATE community_branch b LEFT JOIN blocked x ON x.branch_id=b.id
                SET b.status='ACTIVE' WHERE b.topic_id=? AND b.status='SUSPENDED' AND x.branch_id IS NULL
                """, topic, topic);
        notifyParticipants(topic, review, "SETTLED", now);
        notifyCaseMembers(topic, review.id(), "PUBLISHED", now);
    }

    public void notifyCaseMembers(long topic, long review, String kind, Instant now) {
        jdbc.update("""
                INSERT IGNORE INTO community_review_notice(user_id,topic_id,review_id,kind,created_at)
                SELECT m.user_id,?,?,?,? FROM volunteer_membership m JOIN (
                  SELECT author_id AS user_id FROM community_case WHERE topic_id=?
                  UNION SELECT author_id FROM community_comment WHERE topic_id=? AND status='VISIBLE'
                  UNION SELECT author_id FROM community_contribution WHERE topic_id=? AND status IN ('RUNNING','SUCCEEDED')
                  UNION SELECT v.voter_id FROM review_vote v JOIN review_item r ON r.id=v.review_id
                        JOIN community_case c ON c.source_version_id=r.case_version_id
                        WHERE c.topic_id=? AND v.invalidated_at IS NULL
                  UNION SELECT user_id FROM community_like WHERE topic_id=?
                ) activity ON activity.user_id=m.user_id WHERE m.status='ACTIVE'
                """, topic, review, kind, now, topic, topic, topic, topic, topic);
    }

    private void notifyParticipants(long topic, ReviewRepository.ReviewRow review, String kind, Instant now) {
        jdbc.update("""
                INSERT IGNORE INTO community_review_notice(user_id,topic_id,review_id,kind,created_at)
                SELECT m.user_id,?,?,?,? FROM volunteer_membership m JOIN (
                  SELECT created_by AS user_id FROM material_proposal WHERE id=?
                  UNION SELECT c.author_id FROM proposal_contribution pc JOIN community_contribution c ON c.id=pc.contribution_id
                        WHERE pc.proposal_id=?
                  UNION SELECT voter_id FROM review_vote WHERE review_id=? AND invalidated_at IS NULL
                ) activity ON activity.user_id=m.user_id WHERE m.status='ACTIVE'
                """, topic, review.id(), kind, now, review.proposalId(), review.proposalId(), review.id());
    }

    private long insert(String sql, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public void freeze(long reviewId, ContributionMergeModel.Draft draft) {
        jdbc.update("INSERT INTO community_review_context(review_id,base_review_id,candidate_text,report_json,publication_status) VALUES(?,?,?,CAST(? AS JSON),?)",
                reviewId, draft.assessment().baseReviewId(), draft.mergedText(), json(draft.assessment()),
                "FACT".equals(draft.kind()) ? "WAITING" : "NOT_APPLICABLE");
    }

    public Context context(long reviewId) {
        return jdbc.query("SELECT candidate_text,report_json,publication_status FROM community_review_context WHERE review_id=?",
                (rs, n) -> new Context(rs.getString(1), report(rs.getString(2)), rs.getString(3)), reviewId)
                .stream().findFirst().orElse(new Context(null, ContributionMergeModel.Assessment.unverified(), "NOT_APPLICABLE"));
    }

    public Publication publication(long versionId) {
        return jdbc.query("""
                SELECT p.review_id,c.candidate_text FROM community_case_publication p
                JOIN community_review_context c ON c.review_id=p.review_id
                WHERE p.case_version_id=?
                """, (rs,n) -> new Publication(rs.getLong(1), rs.getString(2)), versionId).stream().findFirst().orElse(null);
    }

    public void notifyMembers(long topicId, long reviewId, String kind, Instant now) {
        jdbc.update("""
                INSERT IGNORE INTO community_review_notice(user_id,topic_id,review_id,kind,created_at)
                SELECT user_id,?,?,?,? FROM volunteer_membership WHERE status='ACTIVE'
                """, topicId, reviewId, kind, now);
    }

    /** Called inside the vote settlement transaction. A stale base never overwrites a newer publication. */
    public void publish(ReviewRepository.ReviewRow review, Instant now) {
        Integer allowed = jdbc.queryForObject("""
                SELECT COUNT(*) FROM review_item r JOIN review_decision d ON d.review_id=r.id AND d.decision='PASS'
                JOIN material_proposal p ON p.id=r.proposal_id AND p.status='ACCEPTED'
                WHERE r.id=? AND r.status='PASSED' AND r.frozen_hash=? AND r.scope='CASE'
                """, Integer.class, review.id(), review.frozenHash());
        if (allowed == null || allowed != 1) return;
        var context = context(review.id());
        if (context.candidateText() == null || !"FACT".equals(review.kind())) return;
        Long topicId = jdbc.queryForObject("SELECT topic_id FROM case_version WHERE id=?", Long.class, review.caseVersionId());
        jdbc.queryForList("SELECT id FROM case_topic WHERE id=? FOR UPDATE", topicId);
        var admitted = jdbc.queryForList("SELECT redacted_text FROM community_case WHERE source_version_id=? AND status='VISIBLE' FOR UPDATE",
                String.class, review.caseVersionId());
        if (admitted.isEmpty()) return;
        var current = publication(review.caseVersionId());
        var main = main(topicId);
        Long headId = main == null || main.headRevisionId() == null ? null : Long.valueOf(main.headRevisionId());
        boolean branchAcceptsLegacy = main != null && (headId == null && "DRAFT".equals(main.status())
                || "ACTIVE".equals(main.status()) && headId != null && current != null
                    && Long.toString(current.reviewId()).equals(revision(headId).reviewId()));
        if (!branchAcceptsLegacy
                || !Objects.equals(context.assessment().baseReviewId(), current == null ? null : Long.toString(current.reviewId()))) {
            jdbc.update("UPDATE community_review_context SET publication_status='BLOCKED' WHERE review_id=?", review.id());
            notifyMembers(topicId, review.id(), "BASE_CHANGED", now);
            return;
        }
        jdbc.update("""
                INSERT INTO community_case_publication(case_version_id,review_id,published_at)
                VALUES(?,?,?) ON DUPLICATE KEY UPDATE review_id=VALUES(review_id),published_at=VALUES(published_at)
                """, review.caseVersionId(), review.id(), now);
        long branchId = Long.parseLong(main.branchId());
        bind(review.id(), "AMEND", branchId, headId, null, current == null ? admitted.getFirst() : current.text());
        publishRevision(review.id(), branchId, headId, headId, context.candidateText(),
                context.assessment().summary(), List.of(), now);
        notifyMembers(topicId, review.id(), "PUBLISHED", now);
    }

    public void assessment(long contributionId, String code, String reason) {
        String safe = CommunityRedactor.display(reason);
        jdbc.update("""
                INSERT INTO community_contribution_assessment(contribution_id,code,reason) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE code=VALUES(code),reason=VALUES(reason)
                """, contributionId, code, safe.length() > 2000 ? safe.substring(0,2000) : safe);
    }

    public boolean moderationApproved(long contributionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM community_contribution_assessment
                WHERE contribution_id=? AND moderation_approved_by IS NOT NULL)
                """, Boolean.class, contributionId));
    }

    public List<Notice> notices(long userId, long before) {
        return jdbc.query("""
                SELECT n.*, c.category,
                       CASE WHEN c.approved_title_version_id=c.source_version_id THEN c.approved_title END AS case_title
                FROM community_review_notice n
                JOIN community_case c ON c.topic_id=n.topic_id AND c.status='VISIBLE'
                WHERE n.user_id=? AND n.id<? ORDER BY n.id DESC LIMIT 30
                """, (rs,n) -> new Notice(rs.getString("id"), rs.getString("topic_id"), rs.getString("review_id"),
                rs.getString("kind"), rs.getTimestamp("read_at") != null, rs.getTimestamp("created_at").toInstant(),
                rs.getString("case_title"), rs.getString("category")), userId, before);
    }

    public boolean readNotice(long userId, long noticeId, Instant now) {
        return jdbc.update("UPDATE community_review_notice SET read_at=COALESCE(read_at,?) WHERE id=? AND user_id=?",
                now, noticeId, userId) == 1;
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception ex) { throw new IllegalStateException("Cannot store review assessment", ex); }
    }
    private ContributionMergeModel.Assessment report(String value) {
        return read(value, ContributionMergeModel.Assessment.class);
    }

    private <T> T read(String value, Class<T> type) {
        try { return mapper.readValue(value, type); }
        catch (Exception ex) { throw new IllegalStateException("Invalid stored review assessment", ex); }
    }

    private List<String> strings(String value) {
        try { return mapper.readValue(value, new TypeReference<List<String>>() {}); }
        catch (Exception ex) { throw new IllegalStateException("Invalid stored revision modes", ex); }
    }
}
