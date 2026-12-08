package com.aiscam.antiscam.volunteer.submission;

import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class VoiceTranscriptRepository {
    record Row(long id, long ownerId, String purpose, String jobId, String status, String audioRef, String mimeType,
               long byteSize, String text, String errorCode, Instant expiresAt) {}
    record Receipt(byte[] hash, long transcriptId) {}

    private final JdbcTemplate jdbc;

    VoiceTranscriptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Row> find(long id) {
        return jdbc.query("""
                SELECT id, owner_id, purpose, job_id, status, audio_ref, mime_type, byte_size,
                       transcript_text, error_code, expires_at
                FROM voice_transcript WHERE id = ?
                """, (rs, n) -> new Row(rs.getLong("id"), rs.getLong("owner_id"), rs.getString("purpose"),
                rs.getString("job_id"), rs.getString("status"), rs.getString("audio_ref"),
                rs.getString("mime_type"), rs.getLong("byte_size"), rs.getString("transcript_text"),
                rs.getString("error_code"), rs.getTimestamp("expires_at").toInstant()), id)
                .stream().findFirst();
    }

    Optional<Receipt> receipt(String actor, String operation, String key) {
        return jdbc.query("""
                SELECT request_hash, result_ref FROM command_receipt
                WHERE actor_scope = ? AND operation = ? AND request_key = ?
                """, (rs, n) -> new Receipt(rs.getBytes(1), Long.parseLong(rs.getString(2))), actor, operation, key)
                .stream().findFirst();
    }

    long create(long ownerId, String purpose, String audioRef, String mimeType, long byteSize,
                Instant expiresAt, String actor, String operation, String requestKey, byte[] hash, Instant now) {
        jdbc.update("""
                INSERT INTO voice_transcript
                (owner_id, purpose, status, audio_ref, mime_type, byte_size, expires_at, created_at, updated_at)
                VALUES (?, ?, 'PENDING', ?, ?, ?, ?, ?, ?)
                """, ownerId, purpose, audioRef, mimeType, byteSize, expiresAt, now, now);
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        String ref = "voice_transcript:" + id;
        jdbc.update("""
                INSERT INTO domain_job
                (kind, business_key, payload_ref, status, attempts, run_after, created_at, updated_at)
                VALUES ('VOICE_TRANSCRIPT', ?, ?, 'QUEUED', 0, ?, ?, ?)
                """, ref, ref, now, now, now);
        long jobId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("UPDATE voice_transcript SET job_id = ? WHERE id = ?", jobId, id);
        jdbc.update("""
                INSERT INTO command_receipt (actor_scope, operation, request_key, request_hash, result_ref, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, actor, operation, requestKey, hash, Long.toString(id), now);
        return id;
    }

    /** The transcript write is fenced by the worker's current lease generation, not only by PENDING status. */
    boolean ready(long id, String text, Instant now, long jobId, int generation) {
        return jdbc.update("""
                UPDATE voice_transcript v JOIN domain_job j ON j.id = v.job_id
                SET v.status = 'READY', v.transcript_text = ?, v.error_code = NULL, v.updated_at = ?
                WHERE v.id = ? AND v.job_id = ? AND j.status = 'RUNNING' AND j.lease_generation = ?
                """, text, now, id, jobId, generation) == 1;
    }

    /** A stale worker must not turn a newer attempt's transcript into FAILED. */
    boolean failed(long id, String errorCode, Instant now, long jobId, int generation) {
        return jdbc.update("""
                UPDATE voice_transcript v JOIN domain_job j ON j.id = v.job_id
                SET v.status = 'FAILED', v.error_code = ?, v.updated_at = ?
                WHERE v.id = ? AND v.job_id = ? AND j.status = 'RUNNING' AND j.lease_generation = ?
                """, errorCode, now, id, jobId, generation) == 1;
    }

    /** Expiry is terminal even when the caller's request fails and its transaction rolls back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    boolean expired(long id, Instant now) {
        return jdbc.update("""
                UPDATE voice_transcript SET status = 'EXPIRED', updated_at = ?
                WHERE id = ? AND status <> 'EXPIRED'
                """, now, id) == 1;
    }
}
