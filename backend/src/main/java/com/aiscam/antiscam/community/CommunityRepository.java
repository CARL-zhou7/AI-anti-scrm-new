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

    public record CommentRow(long id, long topicId, long authorId, String body, String status, Instant createdAt) {
        public boolean visible() {
            return "VISIBLE".equals(status);
        }
    }

    public record ContributionRow(long id, long topicId, long caseVersionId, long baseVersionId, long authorId,
                                  String body, List<String> sourceRefs, Long sourceCommentId, String status,
                                  Long jobId, String errorCode, Instant createdAt, Instant updatedAt) {}

    public record Receipt(byte[] hash, String resultRef) {}

    public record MetricRow(long topicId, long versionId, String category, Instant admittedAt, int voters7d,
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
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT cc.id, cc.topic_id, cc.source_version_id, cc.author_id, cc.category, cc.redacted_text,
                       cc.stars, cc.unsourced, cc.redacted_sources, cc.admitted_at
                FROM community_case cc WHERE cc.status = 'VISIBLE'
                """);
        if (category != null) {
            sql.append(" AND cc.category = ?");
            args.add(category);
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

    public long insertComment(long topicId, long authorId, String body, String status, Instant now) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO community_comment (topic_id, author_id, body, status, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, topicId);
            ps.setLong(2, authorId);
            ps.setString(3, body);
            ps.setString(4, status);
            ps.setObject(5, now);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public Optional<CommentRow> comment(long commentId) {
        return jdbc.query("""
                SELECT id, topic_id, author_id, body, status, created_at FROM community_comment WHERE id = ?
                """, (rs, n) -> new CommentRow(rs.getLong("id"), rs.getLong("topic_id"), rs.getLong("author_id"),
                rs.getString("body"), rs.getString("status"), instant(rs, "created_at")),
                commentId).stream().findFirst();
    }

    /** Discussion tab order: newest first, paged backwards with a (createdAt, id) before-cursor. */
    public List<CommentRow> comments(long topicId, Instant before, long beforeId, int size) {
        if (before == null) {
            return jdbc.query("""
                    SELECT id, topic_id, author_id, body, status, created_at FROM community_comment
                    WHERE topic_id = ? AND status <> 'HIDDEN' ORDER BY created_at DESC, id DESC LIMIT ?
                    """, (rs, n) -> new CommentRow(rs.getLong("id"), rs.getLong("topic_id"),
                    rs.getLong("author_id"), rs.getString("body"), rs.getString("status"),
                    instant(rs, "created_at")), topicId, size);
        }
        return jdbc.query("""
                SELECT id, topic_id, author_id, body, status, created_at FROM community_comment
                WHERE topic_id = ? AND status <> 'HIDDEN' AND (created_at < ? OR (created_at = ? AND id < ?))
                ORDER BY created_at DESC, id DESC LIMIT ?
                """, (rs, n) -> new CommentRow(rs.getLong("id"), rs.getLong("topic_id"),
                rs.getLong("author_id"), rs.getString("body"), rs.getString("status"),
                instant(rs, "created_at")), topicId, before, before, beforeId, size);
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

    public void updateContribution(long id, String status, String errorCode, Long jobId, Instant now) {
        jdbc.update("""
                UPDATE community_contribution SET status = ?, error_code = ?, job_id = COALESCE(?, job_id),
                    updated_at = ? WHERE id = ?
                """, status, errorCode, jobId, now, id);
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
                        AND mp.created_at BETWEEN ? AND ?) AS supplements_7d,
                  (SELECT COUNT(*) FROM community_like cl
                      WHERE cl.topic_id = cc.topic_id AND cl.created_at BETWEEN ? AND ?) AS likes_7d,
                  (SELECT MAX(cm2.created_at) FROM community_comment cm2
                      WHERE cm2.topic_id = cc.topic_id AND cm2.status = 'VISIBLE') AS last_discussion_at
                FROM community_case cc
                WHERE cc.status = 'VISIBLE'
                  AND EXISTS (SELECT 1 FROM review_decision rd JOIN review_item r ON r.id = rd.review_id
                              WHERE r.case_version_id = cc.source_version_id AND r.kind = 'FACT'
                                AND rd.decision = 'PASS')
                """, (rs, n) -> new MetricRow(rs.getLong("topic_id"), rs.getLong("source_version_id"),
                rs.getString("category"), instant(rs, "admitted_at"),
                rs.getInt("voters_7d"), rs.getInt("comments_7d"), rs.getInt("supplements_7d"),
                rs.getInt("likes_7d"), instant(rs, "last_discussion_at")),
                from, to, from, to, from, to, from, to);
    }

    /**
     * Contributions whose AI merge job gave up, plus contributions whose input could not be proven safe and were
     * therefore never sent to the model: both stay traceable for an admin without exposing the original text.
     */
    public List<ContributionRow> pendingContributions(int size) {
        return jdbc.query("""
                SELECT cc.id, cc.topic_id, cc.case_version_id, cc.base_version_id, cc.author_id, cc.body,
                       cc.source_refs, cc.source_comment_id, cc.status, cc.job_id, cc.error_code,
                       cc.created_at, cc.updated_at
                FROM community_contribution cc LEFT JOIN domain_job j ON j.id = cc.job_id
                WHERE cc.status <> 'SUCCEEDED' AND (j.status = 'FAILED' OR cc.job_id IS NULL OR j.id IS NULL)
                ORDER BY cc.updated_at DESC LIMIT ?
                """, this::contributionRow, size);
    }

    public boolean reopenJob(long jobId, Instant now) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', run_after = ?, last_error_code = NULL, attempts = 0,
                    lease_generation = lease_generation + 1, updated_at = ?
                WHERE id = ? AND status = 'FAILED'
                """, now, now, jobId) == 1;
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
