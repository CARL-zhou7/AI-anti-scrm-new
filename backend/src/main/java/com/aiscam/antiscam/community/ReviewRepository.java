package com.aiscam.antiscam.community;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** Frozen review items, immutable votes, decisions and tally snapshots. */
@Repository
public class ReviewRepository {
    public static final String RULES_VERSION = "V4-REVIEW-1";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public ReviewRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public record ReviewRow(long id, long caseVersionId, long proposalId, String kind, String directionKey,
                            int revision, String objectKey, String frozenHash, String evidenceJson,
                            String applicableModesJson, String diffJson, String effect, String scope, String status,
                            Instant openedAt, Instant eligibleAt, Instant closedAt, int minVoters, int minPercent,
                            int rowVersion, boolean unsourced) {}

    public record VoteRow(long voterId, String position, Instant castAt, Instant invalidatedAt) {}

    public record Counts(int valid, int forVotes, int againstVotes) {}

    public record DecisionRow(long reviewId, String decision, int validVotes, int forVotes, int againstVotes,
                              int minPercent, String tallyJson, Instant decidedAt, Long factVersionId) {}

    public Optional<ReviewRow> find(long reviewId) {
        return select("WHERE r.id = ?", reviewId);
    }

    public Optional<ReviewRow> lock(long reviewId) {
        return select("WHERE r.id = ? FOR UPDATE", reviewId);
    }

    private Optional<ReviewRow> select(String where, long arg) {
        return jdbc.query("""
                SELECT r.id, r.case_version_id, r.proposal_id, r.kind, r.direction_key, r.revision, r.object_key,
                       r.frozen_hash, r.evidence_json, r.applicable_modes_json, r.diff_json, r.effect, r.scope,
                       r.status, r.opened_at, r.eligible_at, r.closed_at, r.min_voters, r.min_percent, r.row_version,
                       r.unsourced
                FROM review_item r %s
                """.formatted(where), (rs, n) -> new ReviewRow(rs.getLong("id"), rs.getLong("case_version_id"),
                rs.getLong("proposal_id"), rs.getString("kind"), rs.getString("direction_key"),
                rs.getInt("revision"), rs.getString("object_key"), rs.getString("frozen_hash"),
                rs.getString("evidence_json"), rs.getString("applicable_modes_json"), rs.getString("diff_json"),
                rs.getString("effect"), rs.getString("scope"), rs.getString("status"), instant(rs, "opened_at"),
                instant(rs, "eligible_at"), instant(rs, "closed_at"),
                rs.getInt("min_voters"), rs.getInt("min_percent"), rs.getInt("row_version"),
                rs.getBoolean("unsourced")), arg)
                .stream().findFirst();
    }

    public List<ReviewRow> listByCaseVersion(long caseVersionId, Instant before, long beforeId, int size) {
        if (before == null) {
            return jdbc.query("""
                    SELECT id, case_version_id, proposal_id, kind, direction_key, revision, object_key, frozen_hash,
                           evidence_json, applicable_modes_json, diff_json, effect, scope, status, opened_at,
                           eligible_at, closed_at, min_voters, min_percent, row_version, unsourced
                    FROM review_item WHERE case_version_id = ?
                    ORDER BY opened_at DESC, id DESC LIMIT ?
                    """, this::row, caseVersionId, size);
        }
        return jdbc.query("""
                SELECT id, case_version_id, proposal_id, kind, direction_key, revision, object_key, frozen_hash,
                       evidence_json, applicable_modes_json, diff_json, effect, scope, status, opened_at,
                       eligible_at, closed_at, min_voters, min_percent, row_version, unsourced
                FROM review_item WHERE case_version_id = ?
                  AND (opened_at < ? OR (opened_at = ? AND id < ?))
                ORDER BY opened_at DESC, id DESC LIMIT ?
                """, this::row, caseVersionId, before, before, beforeId, size);
    }

    private ReviewRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ReviewRow(rs.getLong("id"), rs.getLong("case_version_id"), rs.getLong("proposal_id"),
                rs.getString("kind"), rs.getString("direction_key"), rs.getInt("revision"),
                rs.getString("object_key"), rs.getString("frozen_hash"), rs.getString("evidence_json"),
                rs.getString("applicable_modes_json"), rs.getString("diff_json"), rs.getString("effect"),
                rs.getString("scope"), rs.getString("status"), instant(rs, "opened_at"),
                instant(rs, "eligible_at"), instant(rs, "closed_at"), rs.getInt("min_voters"),
                rs.getInt("min_percent"), rs.getInt("row_version"), rs.getBoolean("unsourced"));
    }

    public List<VoteRow> votes(long reviewId) {
        return jdbc.query("""
                SELECT voter_id, position, cast_at, invalidated_at FROM review_vote WHERE review_id = ? ORDER BY id
                """, (rs, n) -> new VoteRow(rs.getLong("voter_id"), rs.getString("position"),
                instant(rs, "cast_at"), instant(rs, "invalidated_at")), reviewId);
    }

    public Optional<VoteRow> vote(long reviewId, long voterId) {
        return jdbc.query("""
                SELECT voter_id, position, cast_at, invalidated_at FROM review_vote
                WHERE review_id = ? AND voter_id = ?
                """, (rs, n) -> new VoteRow(rs.getLong("voter_id"), rs.getString("position"),
                instant(rs, "cast_at"), instant(rs, "invalidated_at")),
                reviewId, voterId).stream().findFirst();
    }

    public Counts counts(long reviewId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS valid,
                       COALESCE(SUM(position = 'FOR'), 0) AS for_votes,
                       COALESCE(SUM(position = 'AGAINST'), 0) AS against_votes
                FROM review_vote WHERE review_id = ? AND invalidated_at IS NULL
                """, (rs, n) -> new Counts(rs.getInt("valid"), rs.getInt("for_votes"), rs.getInt("against_votes")),
                reviewId);
    }

    /** Same voter on the same item keeps only their latest valid position. */
    public void upsertVote(long reviewId, long voterId, long membershipVersion, String position, Instant now) {
        jdbc.update("""
                INSERT INTO review_vote (review_id, voter_id, position, membership_version, cast_at, invalidated_at)
                VALUES (?, ?, ?, ?, ?, NULL)
                ON DUPLICATE KEY UPDATE position = VALUES(position), membership_version = VALUES(membership_version),
                    cast_at = VALUES(cast_at)
                """, reviewId, voterId, position, membershipVersion, now);
    }

    /** Removes the voter's still-valid position; a voided vote is never resurrected by withdrawal. */
    public int deleteVote(long reviewId, long voterId) {
        return jdbc.update("""
                DELETE FROM review_vote WHERE review_id = ? AND voter_id = ? AND invalidated_at IS NULL
                """, reviewId, voterId);
    }

    public int invalidateVote(long reviewId, long voterId, String reason, Instant now) {
        return jdbc.update("""
                UPDATE review_vote SET invalidated_at = ?, void_reason = ?
                WHERE review_id = ? AND voter_id = ? AND invalidated_at IS NULL
                """, now, reason, reviewId, voterId);
    }

    public Optional<DecisionRow> decision(long reviewId) {
        return jdbc.query("""
                SELECT review_id, decision, valid_votes, for_votes, against_votes, min_percent, tally_json,
                       decided_at, fact_version_id
                FROM review_decision WHERE review_id = ?
                """, (rs, n) -> new DecisionRow(rs.getLong("review_id"), rs.getString("decision"),
                rs.getInt("valid_votes"), rs.getInt("for_votes"), rs.getInt("against_votes"),
                rs.getInt("min_percent"), rs.getString("tally_json"),
                instant(rs, "decided_at"), rs.getObject("fact_version_id", Long.class)),
                reviewId).stream().findFirst();
    }

    public int insertDecision(long reviewId, String decision, Counts counts, int minPercent, String tallyJson,
                              Long factVersionId, Instant now) {
        try {
            return jdbc.update("""
                    INSERT INTO review_decision (review_id, decision, valid_votes, for_votes, against_votes,
                        min_percent, rules_version, tally_json, fact_version_id, decided_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), ?, ?)
                    """, reviewId, decision, counts.valid(), counts.forVotes(), counts.againstVotes(), minPercent,
                    RULES_VERSION, tallyJson, factVersionId, now);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            return 0;
        }
    }

    public int closeReview(long reviewId, String status, Instant now) {
        return jdbc.update("""
                UPDATE review_item SET status = ?, closed_at = ?, row_version = row_version + 1
                WHERE id = ? AND status = 'OPEN'
                """, status, now, reviewId);
    }

    public void supersedeOpen(String objectKey, Instant now) {
        jdbc.update("""
                UPDATE review_item SET status = 'SUPERSEDED', closed_at = ?, row_version = row_version + 1,
                    effect = effect
                WHERE object_key = ? AND status = 'OPEN'
                """, now, objectKey);
    }

    public void supersedeContribution(long contribution, Instant now) {
        jdbc.update("""
                UPDATE review_item r JOIN material_proposal p ON p.id=r.proposal_id
                SET r.status='SUPERSEDED',r.closed_at=?,r.row_version=r.row_version+1
                WHERE p.source_contribution_id=? AND r.status='OPEN'
                """, now, contribution);
    }

    public int nextRevision(long caseVersionId, String kind, String directionKey) {
        Integer max = jdbc.queryForObject("""
                SELECT COALESCE(MAX(revision), 0) FROM material_proposal
                WHERE case_version_id = ? AND kind = ? AND direction_key = ?
                """, Integer.class, caseVersionId, kind, directionKey);
        return (max == null ? 0 : max) + 1;
    }

    public long insertProposal(long caseVersionId, long createdBy, Long sourceContributionId, ContributionMergeModel.Draft draft,
                               int revision, String status, Instant now) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO material_proposal (case_version_id, kind, scope, direction_key, revision, target_ref,
                        merged_text, delta_json, evidence_json, applicable_modes_json, source_contribution_id, status,
                        required_fact_version_id, created_by, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), CAST(? AS JSON), ?, ?, NULL,
                        ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, caseVersionId);
            ps.setString(2, draft.kind());
            ps.setString(3, draft.scope());
            ps.setString(4, draft.directionKey());
            ps.setInt(5, revision);
            ps.setString(6, "case_version:" + caseVersionId);
            ps.setString(7, draft.mergedText());
            ps.setString(8, json(draft.diff()));
            ps.setString(9, json(draft.evidence()));
            ps.setString(10, draft.applicableModes() == null || draft.applicableModes().isEmpty()
                    ? null : json(draft.applicableModes()));
            ps.setObject(11, sourceContributionId);
            ps.setString(12, status);
            ps.setLong(13, createdBy);
            ps.setObject(14, now);
            ps.setObject(15, now);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /**
     * Freezes the admitted revision as a single fact review object. Admission never opens an adaptation review by
     * itself: an adaptation ticket needs a concrete proposed change, evidence and applicable mode from a
     * contribution. No material or public profile is published by admission.
     */
    public long insertAdmissionFactReview(long caseVersionId, long createdBy, String text,
                                          List<CommunityViews.Source> sources, boolean unsourced, Instant now) {
        String effect = "通过后作为主分支的创作基础"
                + (unsourced ? "。无来源案例保留“无来源”标记，不视为已核实事实，也不自动用于实时来电判断" : "");
        var fact = new ContributionMergeModel.Draft("FACT", "CASE", "fact", text, sources,
                List.of(), effect, List.of());
        String objectKey = "case_version:" + caseVersionId + "|FACT|fact";
        int revision = nextRevision(caseVersionId, "FACT", "fact");
        supersedeOpen(objectKey, now);
        long proposalId = insertProposal(caseVersionId, createdBy, null, fact, revision, "FROZEN", now);
        return insertReview(caseVersionId, proposalId, objectKey,
                ContributionMergeApplier.frozenHash(objectKey, revision, fact), fact, revision, unsourced, now,
                now.plus(Duration.ofHours(24)), 80);
    }

    public long insertReview(long caseVersionId, long proposalId, String objectKey, String frozenHash,
                             ContributionMergeModel.Draft draft, int revision, boolean unsourced, Instant now,
                             Instant eligibleAt, int minPercent) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO review_item (case_version_id, proposal_id, kind, direction_key, revision, object_key,
                        frozen_hash, evidence_json, applicable_modes_json, diff_json, effect, scope, status, opened_at,
                        eligible_at, closed_at, min_voters, min_percent, row_version, unsourced, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), CAST(? AS JSON), ?, ?, 'OPEN',
                        ?, ?, NULL, 3, ?, 0, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, caseVersionId);
            ps.setLong(2, proposalId);
            ps.setString(3, draft.kind());
            ps.setString(4, draft.directionKey());
            ps.setInt(5, revision);
            ps.setString(6, objectKey);
            ps.setString(7, frozenHash);
            ps.setString(8, json(draft.evidence()));
            ps.setString(9, draft.applicableModes() == null || draft.applicableModes().isEmpty()
                    ? null : json(draft.applicableModes()));
            ps.setString(10, json(draft.diff()));
            ps.setString(11, draft.effect());
            ps.setString(12, draft.scope());
            ps.setObject(13, now);
            ps.setObject(14, eligibleAt);
            ps.setInt(15, minPercent);
            ps.setBoolean(16, unsourced);
            ps.setObject(17, now);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /**
     * When a newer proposal of the same case version, kind and direction is adopted, older adopted proposals of that
     * same direction stop being "still effective" for ranking. Decisions themselves are immutable and independent
     * directions stay accepted: only the replaced review object/direction is superseded.
     */
    public int supersedeAccepted(long caseVersionId, String kind, String directionKey, long keepProposalId,
                                 Instant now) {
        return jdbc.update("""
                UPDATE material_proposal SET status = 'SUPERSEDED', updated_at = ?
                WHERE case_version_id = ? AND kind = ? AND direction_key = ?
                  AND status = 'ACCEPTED' AND id <> ?
                """, now, caseVersionId, kind, directionKey, keepProposalId);
    }

    public void markProposal(long proposalId, String decision, Instant now) {
        String status = switch (decision) {
            case "PASS" -> "ACCEPTED";
            case "REJECT" -> "REJECTED";
            default -> decision;
        };
        jdbc.update("UPDATE material_proposal SET status = ?, updated_at = ? WHERE id = ?", status, now, proposalId);
    }

    public Optional<Long> passedFactVersion(long caseVersionId) {
        return jdbc.query("""
                SELECT r.case_version_id FROM review_decision d JOIN review_item r ON r.id = d.review_id
                WHERE r.case_version_id = ? AND r.kind = 'FACT' AND d.decision = 'PASS'
                ORDER BY d.decided_at DESC, d.id DESC LIMIT 1
                """, (rs, n) -> rs.getLong(1), caseVersionId).stream().findFirst();
    }

    /** Open reviews whose 24h window has elapsed and that already hold enough valid votes. */
    public List<Long> dueSettlements(Instant now, int limit) {
        return jdbc.query("""
                SELECT r.id FROM review_item r
                JOIN (SELECT review_id, COUNT(*) AS valid FROM review_vote
                      WHERE invalidated_at IS NULL GROUP BY review_id) v ON v.review_id = r.id
                WHERE r.status = 'OPEN' AND r.eligible_at <= ? AND v.valid >= r.min_voters
                  AND NOT EXISTS (SELECT 1 FROM community_review_binding w JOIN community_branch b ON b.id=w.branch_id
                                  WHERE w.review_id=r.id AND w.action='AMEND' AND b.status<>'ACTIVE'
                                    AND w.revalidates_review_id IS NULL)
                ORDER BY r.eligible_at, r.id LIMIT ?
                """, (rs, n) -> rs.getLong(1), now, limit);
    }

    public List<CommunityViews.Source> evidence(ReviewRow review) {
        try {
            return mapper.readValue(review.evidenceJson(), new TypeReference<List<CommunityViews.Source>>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("frozen review evidence is not valid JSON", ex);
        }
    }

    public List<CommunityViews.DiffView> diff(ReviewRow review) {
        try {
            return mapper.readValue(review.diffJson(), new TypeReference<List<CommunityViews.DiffView>>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("frozen review diff is not valid JSON", ex);
        }
    }

    public List<String> applicableModes(ReviewRow review) {
        if (review.applicableModesJson() == null || review.applicableModesJson().isBlank()) return List.of();
        try {
            return mapper.readValue(review.applicableModesJson(), new TypeReference<List<String>>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("frozen review modes are not valid JSON", ex);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize review JSON", ex);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        java.sql.Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
