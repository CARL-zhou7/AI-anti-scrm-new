package com.aiscam.antiscam.volunteer.submission;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read/write projections for check snapshots, transcript linkage and appeals. */
@Repository
class CaseReviewRepository {
    record CheckRow(String verdict, Integer stars, List<String> missing, List<String> questions,
                    String reason, List<String> quoteRefs, int attempt) {}
    record AppealRow(long id, String kind, long topicId, long versionId, String reason, String status,
                     int rowVersion, String assigneeId, String resolution) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    CaseReviewRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    Optional<CheckRow> latest(long versionId, String kind) {
        return jdbc.query("""
                SELECT verdict, stars, missing_json, questions_json, reason, quote_refs_json, attempt
                FROM case_check WHERE version_id = ? AND kind = ?
                ORDER BY attempt DESC, id DESC LIMIT 1
                """, (rs, n) -> new CheckRow(rs.getString("verdict"), rs.getObject("stars", Integer.class),
                        strings(rs.getString("missing_json")), strings(rs.getString("questions_json")),
                        rs.getString("reason"), strings(rs.getString("quote_refs_json")),
                        rs.getInt("attempt")), versionId, kind).stream().findFirst();
    }

    /** Returns 1 when the attempt snapshot is new; a duplicate lease replay leaves the stored result untouched. */
    int insert(long versionId, String kind, int attempt, ContentVerdict verdict, Integer stars,
               List<String> missing, List<String> questions, String reason, List<String> quoteRefs,
               int followupCount, java.time.Instant now) {
        return jdbc.update("""
                INSERT INTO case_check
                (version_id, kind, attempt, verdict, stars, missing_json, questions_json, reason,
                 quote_refs_json, followup_count, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE id = id
                """, versionId, kind, attempt, verdict.name(), stars, json(missing), json(questions), reason,
                json(quoteRefs), followupCount, now);
    }

    String completenessStatus(long versionId) {
        return jdbc.query("""
                SELECT status FROM domain_job WHERE kind = 'COMPLETENESS' AND business_key = ?
                """, (rs, n) -> rs.getString(1), "case_version:" + versionId).stream().findFirst().orElse("FAILED");
    }

    /** Current job state for one check kind of an exact revision, or empty when no job was queued. */
    java.util.Optional<String> jobStatus(long versionId, String kind) {
        return jdbc.query("""
                SELECT status FROM domain_job WHERE kind = ? AND business_key = ?
                ORDER BY id DESC LIMIT 1
                """, (rs, n) -> rs.getString(1), kind, "case_version:" + versionId).stream().findFirst();
    }

    List<String> answers(long versionId) {
        return jdbc.query("SELECT answers_json FROM case_version WHERE id = ?",
                (rs, n) -> strings(rs.getString(1)), versionId).stream().findFirst().orElse(List.of());
    }

    Long transcriptId(long versionId) {
        return jdbc.query("SELECT transcript_id FROM case_version WHERE id = ?",
                (rs, n) -> rs.getObject(1, Long.class), versionId).stream().findFirst().orElse(null);
    }

    Optional<String> transcriptText(long versionId) {
        return jdbc.query("""
                SELECT v.transcript_text FROM case_version cv
                JOIN voice_transcript v ON v.id = cv.transcript_id
                WHERE cv.id = ?
                """, (rs, n) -> rs.getString(1), versionId).stream().findFirst();
    }

    List<String> issuedQuestions(long topicId) {
        return jdbc.query("""
                SELECT cc.questions_json FROM case_check cc
                JOIN case_version cv ON cv.id = cc.version_id
                WHERE cv.topic_id = ? AND cc.kind = 'COMPLETENESS'
                """, (rs, n) -> strings(rs.getString(1)), topicId).stream().flatMap(List::stream).toList();
    }

    Optional<Long> openAppeal(long reporterId, long versionId) {
        return jdbc.query("""
                SELECT id FROM admin_issue
                WHERE reporter_id = ? AND version_id = ? AND status IN ('OPEN', 'IN_PROGRESS')
                ORDER BY id LIMIT 1
                """, (rs, n) -> rs.getLong(1), reporterId, versionId).stream().findFirst();
    }

    long createAppeal(long reporterId, long topicId, long versionId, String reason, java.time.Instant now) {
        jdbc.update("""
                INSERT INTO admin_issue
                (reporter_id, kind, target_ref, topic_id, version_id, reason, status, row_version,
                 created_at, updated_at)
                VALUES (?, 'APPEAL', ?, ?, ?, ?, 'OPEN', 0, ?, ?)
                """, reporterId, "case_version:" + versionId, topicId, versionId, reason, now, now);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    Optional<AppealRow> appeal(long id, long reporterId) {
        return jdbc.query("""
                SELECT id, kind, topic_id, version_id, reason, status, row_version, assignee_id, resolution
                FROM admin_issue WHERE id = ? AND reporter_id = ?
                """, (rs, n) -> new AppealRow(rs.getLong("id"), rs.getString("kind"), rs.getLong("topic_id"),
                        rs.getLong("version_id"), rs.getString("reason"), rs.getString("status"),
                        rs.getInt("row_version"), rs.getString("assignee_id"), rs.getString("resolution")),
                id, reporterId)
                .stream().findFirst();
    }

    private List<String> strings(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            JsonNode node = mapper.readTree(raw);
            if (!node.isArray()) return List.of();
            var values = new ArrayList<String>();
            for (JsonNode item : node) if (item.isTextual()) values.add(item.asText());
            return List.copyOf(values);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored check snapshot is not valid JSON", ex);
        }
    }

    private String json(List<String> values) {
        try {
            return mapper.writeValueAsString(values == null ? List.of() : values);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to store check snapshot", ex);
        }
    }
}
