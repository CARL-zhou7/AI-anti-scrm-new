package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SubmissionRepository {
    record Receipt(byte[] hash, long versionId) {}

    private final EntityManager em;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    SubmissionRepository(EntityManager em, JdbcTemplate jdbc, ObjectMapper mapper) {
        this.em = em;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    CaseTopic owned(long author, long topicId) {
        return em.createQuery("from CaseTopic where id = :id and authorId = :author", CaseTopic.class)
                .setParameter("id", topicId).setParameter("author", author)
                .getResultList().stream().findFirst().orElseThrow(ApiException::notFound);
    }

    CaseVersion version(long author, Long topicId, long versionId) {
        var version = em.find(CaseVersion.class, versionId);
        if (version == null || version.createdBy != author || topicId != null && topicId != version.topicId) {
            throw ApiException.notFound();
        }
        return version;
    }

    CaseTopic topic(long topicId) {
        var topic = em.find(CaseTopic.class, topicId);
        if (topic == null) throw ApiException.notFound();
        return topic;
    }

    CaseVersion versionInTopic(long topicId, long versionId) {
        var version = em.find(CaseVersion.class, versionId);
        if (version == null || version.topicId != topicId) throw ApiException.notFound();
        return version;
    }

    List<CaseEvidence> evidence(CaseVersion version) {
        return em.createQuery("""
                from CaseEvidence where versionId = :id and ownerId = :owner and status = 'ACTIVE' order by id
                """, CaseEvidence.class).setParameter("id", version.id)
                .setParameter("owner", version.createdBy).getResultList();
    }

    List<CaseTopic> list(long author, Instant before, long id, int size) {
        return em.createQuery("""
                from CaseTopic where authorId = :author
                  and (:before is null or updatedAt < :before or (updatedAt = :before and id < :id))
                order by updatedAt desc, id desc
                """, CaseTopic.class).setParameter("author", author).setParameter("before", before)
                .setParameter("id", id).setMaxResults(size).getResultList();
    }

    Optional<Receipt> receipt(String actor, String operation, String key) {
        return jdbc.query("""
                SELECT request_hash, result_ref FROM command_receipt
                WHERE actor_scope = ? AND operation = ? AND request_key = ?
                """, (rs, n) -> new Receipt(rs.getBytes(1), Long.parseLong(rs.getString(2))),
                actor, operation, key).stream().findFirst();
    }

    CaseVersion append(CaseTopic topic, CaseVersion parent, CaseInput input, Instant now) {
        if (topic.id == null) em.persist(topic);
        var version = new CaseVersion(topic, parent, input, now);
        em.persist(version);
        for (var source : input.sources()) em.persist(new CaseEvidence(version, source));
        topic.currentDraftId = version.id;
        topic.updatedAt = now;
        topic.status = "PRIVATE";
        em.flush();
        // JSON columns are outside the immutable entity mapping; they are written once with the version.
        jdbc.update("UPDATE case_version SET answers_json = CAST(? AS JSON), transcript_id = ? WHERE id = ?",
                json(input.answers()), input.transcriptId(), version.id);
        return version;
    }

    private String json(List<String> values) {
        try {
            return mapper.writeValueAsString(values);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法保存补充回答", ex);
        }
    }

    void register(CaseVersion version, String actor, String operation, String key, byte[] hash) {
        String ref = "case_version:" + version.id;
        Instant now = version.createdAt;
        for (String kind : List.of("CONTENT", "COMPLETENESS")) {
            jdbc.update("""
                    INSERT INTO domain_job
                    (kind, business_key, payload_ref, status, attempts, run_after, created_at, updated_at)
                    VALUES (?, ?, ?, 'QUEUED', 0, ?, ?, ?)
                    """, kind, ref, ref, now, now, now);
        }
        jdbc.update("""
                INSERT INTO command_receipt (actor_scope, operation, request_key, request_hash, result_ref, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, actor, operation, key, hash, version.id.toString(), now);
    }

    void recordReceipt(String actor, String operation, String key, byte[] hash, String resultRef, Instant now) {
        jdbc.update("""
                INSERT INTO command_receipt (actor_scope, operation, request_key, request_hash, result_ref, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, actor, operation, key, hash, resultRef, now);
    }

    String completeness(long versionId) {
        return jdbc.queryForObject("""
                SELECT status FROM domain_job WHERE kind = 'COMPLETENESS' AND business_key = ?
                """, String.class, "case_version:" + versionId);
    }
}
