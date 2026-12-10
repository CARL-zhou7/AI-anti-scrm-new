package com.aiscam.antiscam.video.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Small idempotency ledger over {@code command_receipt}: one row per (actor, operation, request key) so that a retried
 * generate/share request replays the same result instead of creating a second video or a second live link.
 */
@Repository
class VideoCommandRepository {
    record Receipt(String resultRef, byte[] requestHash) {}

    private final JdbcTemplate jdbc;

    VideoCommandRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Receipt> find(String actor, String operation, String requestKey) {
        List<Receipt> rows = jdbc.query("""
                SELECT result_ref, request_hash FROM command_receipt
                WHERE actor_scope = ? AND operation = ? AND request_key = ?
                """, (rs, row) -> new Receipt(rs.getString("result_ref"), rs.getBytes("request_hash")),
                actor, operation, requestKey);
        return rows.stream().findFirst();
    }

    /** Same contract as the submission ledger: a concurrent duplicate is ignored and re-read by the caller. */
    void remember(String actor, String operation, String requestKey, byte[] requestHash, String resultRef, Instant now) {
        try {
            jdbc.update("""
                    INSERT INTO command_receipt
                    (actor_scope, operation, request_key, request_hash, result_ref, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, actor, operation, requestKey, requestHash, resultRef, Timestamp.from(now));
        } catch (DataIntegrityViolationException duplicate) {
            // Another request already recorded the same key; the caller re-reads it and replays that result.
        }
    }
}
