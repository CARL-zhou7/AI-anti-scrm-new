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

    /** Idempotently queues one job per (kind, businessKey) and returns its id. */
    @Transactional
    public long enqueue(String kind, String businessKey, String payloadRef, Instant now) {
        jdbc.update("""
                INSERT INTO domain_job
                (kind, business_key, payload_ref, status, attempts, run_after, created_at, updated_at)
                VALUES (?, ?, ?, 'QUEUED', 0, ?, ?, ?)
                ON DUPLICATE KEY UPDATE payload_ref = VALUES(payload_ref), updated_at = VALUES(updated_at)
                """, kind, businessKey, payloadRef, now, now, now);
        Long id = jdbc.queryForObject(
                "SELECT id FROM domain_job WHERE kind = ? AND business_key = ?", Long.class, kind, businessKey);
        if (id == null) throw new IllegalStateException("domain job disappeared: " + kind + "/" + businessKey);
        return id;
    }

    @Transactional(readOnly = true)
    public String status(String kind, String businessKey) {
        return jdbc.query("SELECT status FROM domain_job WHERE kind = ? AND business_key = ?",
                (rs, row) -> rs.getString(1), kind, businessKey).stream().findFirst().orElse(null);
    }

    /** Re-queues a terminal FAILED job for an explicit user retry. */
    @Transactional
    public boolean requeueFailed(String kind, String businessKey, Instant now) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', run_after = ?, lease_until = NULL,
                  attempts = 0, last_error_code = NULL, updated_at = ?
                WHERE kind = ? AND business_key = ? AND status = 'FAILED'
                """, now, now, kind, businessKey) == 1;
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

    /**
     * Claims due jobs using the database clock only. A lease is considered abandoned when {@code lease_until} is in the
     * past according to MySQL, so a slow JVM or a skewed worker clock cannot steal a live lease. The generation is
     * incremented exactly once for each successful claim.
     */
    @Transactional
    public List<Claim> claim(String kind, int limit, long leaseSeconds) {
        jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', lease_until = NULL, updated_at = NOW(3)
                WHERE status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < NOW(3)
                """);
        var rows = jdbc.query("""
                SELECT id, kind, business_key, payload_ref, lease_generation, attempts
                FROM domain_job
                WHERE kind = ? AND status = 'QUEUED' AND run_after <= NOW(3)
                ORDER BY id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, (rs, n) -> new Claim(rs.getLong("id"), rs.getString("kind"), rs.getString("business_key"),
                        rs.getString("payload_ref"), rs.getInt("lease_generation") + 1, rs.getInt("attempts") + 1),
                kind, limit);
        for (var claim : rows) {
            jdbc.update("""
                    UPDATE domain_job
                    SET status = 'RUNNING', attempts = ?, lease_generation = ?,
                      lease_until = DATE_ADD(NOW(3), INTERVAL ? SECOND), updated_at = NOW(3)
                    WHERE id = ? AND status = 'QUEUED'
                    """, claim.attempts(), claim.generation(), leaseSeconds, claim.id());
        }
        return rows;
    }

    /**
     * Heartbeat for a claimed job: it only extends the lease of the still-current generation. An expired lease, a
     * replaced generation or a cancelled/terminal job makes this a no-op so a late heartbeat can never revive it.
     */
    @Transactional
    public boolean renew(Claim claim, long leaseSeconds) {
        return jdbc.update("""
                UPDATE domain_job
                SET lease_until = DATE_ADD(NOW(3), INTERVAL ? SECOND), updated_at = NOW(3)
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                  AND lease_until IS NOT NULL AND lease_until > NOW(3)
                """, leaseSeconds, claim.id(), claim.generation()) == 1;
    }

    /** Fenced success: only the current generation may win while its lease is still live. */
    @Transactional
    public boolean succeededIfCurrent(Claim claim) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'SUCCEEDED', lease_until = NULL, updated_at = NOW(3)
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                  AND lease_until IS NOT NULL AND lease_until > NOW(3)
                """, claim.id(), claim.generation()) == 1;
    }

    /** Fenced retry: a stale generation can never re-queue a job that was already taken over. */
    @Transactional
    public boolean retryIfCurrent(Claim claim, long delaySeconds, String errorCode) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'QUEUED', run_after = DATE_ADD(NOW(3), INTERVAL ? SECOND),
                  lease_until = NULL, last_error_code = ?, updated_at = NOW(3)
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                  AND lease_until IS NOT NULL AND lease_until > NOW(3)
                """, delaySeconds, errorCode, claim.id(), claim.generation()) == 1;
    }

    /** Fenced failure: a stale generation can never overwrite the state a newer worker now owns. */
    @Transactional
    public boolean failedIfCurrent(Claim claim, String errorCode) {
        return jdbc.update("""
                UPDATE domain_job SET status = 'FAILED', lease_until = NULL, last_error_code = ?, updated_at = NOW(3)
                WHERE id = ? AND status = 'RUNNING' AND lease_generation = ?
                  AND lease_until IS NOT NULL AND lease_until > NOW(3)
                """, errorCode, claim.id(), claim.generation()) == 1;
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
