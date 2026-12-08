package com.aiscam.antiscam.volunteer.submission;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Lease-fenced access to the generic domain job table used by both review checks and transcription. */
@Repository
public class DomainJobRepository {
    public record Claim(long id, String kind, String businessKey, String payloadRef, int generation, int attempts) {}

    private final JdbcTemplate jdbc;

    public DomainJobRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Recovers leases abandoned by a crashed worker and claims due jobs. The generation fence makes every later
     * write from an older claim a no-op, so duplicate or late workers cannot apply a result twice.
     */
    @Transactional
    public List<Claim> claim(String kind, int limit, Instant now, Instant leaseUntil) {
        jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', lease_until = NULL, updated_at = ?
                WHERE status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < ?
                """, now, now);
        var rows = jdbc.query("""
                SELECT id, kind, business_key, payload_ref, lease_generation, attempts
                FROM domain_job
                WHERE kind = ? AND status = 'QUEUED' AND run_after <= ?
                ORDER BY id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, (rs, n) -> new Claim(rs.getLong("id"), rs.getString("kind"), rs.getString("business_key"),
                        rs.getString("payload_ref"), rs.getInt("lease_generation") + 1, rs.getInt("attempts") + 1),
                kind, now, limit);
        for (var claim : rows) {
            jdbc.update("""
                    UPDATE domain_job
                    SET status = 'RUNNING', attempts = ?, lease_generation = ?, lease_until = ?, updated_at = ?
                    WHERE id = ?
                    """, claim.attempts(), claim.generation(), leaseUntil, now, claim.id());
        }
        return rows;
    }

    @Transactional
    public boolean succeeded(Claim claim, Instant now) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'SUCCEEDED', lease_until = NULL, updated_at = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                """, now, claim.id(), claim.generation()) == 1;
    }

    @Transactional
    public boolean retry(Claim claim, Instant now, Instant runAfter, String errorCode) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', run_after = ?, lease_until = NULL,
                  last_error_code = ?, updated_at = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                """, runAfter, errorCode, now, claim.id(), claim.generation()) == 1;
    }

    @Transactional
    public boolean failed(Claim claim, Instant now, String errorCode) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'FAILED', lease_until = NULL, last_error_code = ?, updated_at = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                """, errorCode, now, claim.id(), claim.generation()) == 1;
    }
}
