package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.video.domain.VideoKind;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository.Claim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional fence between one leased video job and the teaching_video / video_share rows it may touch.
 *
 * <p>Every write first re-checks the lease generation and the live lease inside the same database transaction as the
 * domain_job update. A late worker whose lease expired, whose job was cancelled or whose generation was replaced gets
 * zero rows, the transaction rolls back and nothing it produced becomes visible. The job row and the video row are
 * only ever changed atomically together.
 */
@Component
public class VideoJobFence {
    private static final long RETRY_BACKOFF_SECONDS = 15;

    private final DomainJobRepository jobs;
    private final JdbcTemplate jdbc;
    private final VideoProperties properties;
    private final TransactionTemplate transactions;
    private final PersonalAssetLifecycle lifecycle;

    public VideoJobFence(DomainJobRepository jobs, JdbcTemplate jdbc, VideoProperties properties,
            PlatformTransactionManager transactionManager, PersonalAssetLifecycle lifecycle) {
        this.jobs = jobs;
        this.jdbc = jdbc;
        this.properties = properties;
        this.transactions = new TransactionTemplate(transactionManager);
        this.lifecycle = lifecycle;
    }

    /** Starts a render only while this claim still owns a live lease, atomically moving the video to RUNNING. */
    public boolean begin(long videoId, Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockVisible(videoId) || !jobs.renew(claim, properties.getLeaseSeconds())) {
                status.setRollbackOnly();
                return false;
            }
            int running = jdbc.update("""
                    UPDATE teaching_video SET render_status = 'RUNNING', row_version = row_version + 1,
                      updated_at = NOW(3)
                    WHERE id = ? AND deleted_at IS NULL AND render_status IN ('QUEUED', 'RUNNING')
                    """, videoId);
            if (running != 1) {
                status.setRollbackOnly();
                return false;
            }
            return true;
        }));
    }

    /** Heartbeat used while encoding; the repository itself only extends the current generation's lease. */
    public boolean renew(Claim claim) {
        return jobs.renew(claim, properties.getLeaseSeconds());
    }

    /**
     * Publishes a rendered final cut: job SUCCEEDED, video SUCCEEDED with its new object references and (for FULL) the
     * follow-up share-check job are committed as one unit. Any stale generation leaves everything untouched.
     */
    public boolean complete(long videoId, int revision, VideoKind kind, String snapshotRef, String objectRef,
            String subtitleRef, String coverRef, Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockVisible(videoId) || !jobs.succeededIfCurrent(claim)) {
                status.setRollbackOnly();
                return false;
            }
            int videoRows = jdbc.update("""
                    UPDATE teaching_video SET render_status = 'SUCCEEDED', object_ref = ?, subtitle_ref = ?,
                      cover_ref = ?, failure_reason = NULL, row_version = row_version + 1, updated_at = NOW(3)
                    WHERE id = ? AND deleted_at IS NULL AND render_status = 'RUNNING'
                    """, objectRef, subtitleRef, coverRef, videoId);
            if (videoRows != 1) {
                status.setRollbackOnly();
                return false;
            }
            if (kind == VideoKind.FULL) {
                jdbc.update("""
                        INSERT INTO domain_job
                        (kind, business_key, payload_ref, status, attempts, run_after, created_at, updated_at)
                        VALUES (?, ?, ?, 'QUEUED', 0, NOW(3), NOW(3), NOW(3))
                        ON DUPLICATE KEY UPDATE payload_ref = VALUES(payload_ref), updated_at = VALUES(updated_at)
                        """, VideoTaskExecutor.SHARE_KIND,
                        VideoTaskExecutor.shareBusinessKey(videoId, revision), snapshotRef);
            }
            return true;
        }));
    }

    /** Publish a layout-only replacement while preserving the content revision and existing share tokens. */
    public boolean replaceLayout(long videoId, String expectedObjectRef, String objectRef,
            String subtitleRef, String coverRef, Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockVisible(videoId) || !jobs.succeededIfCurrent(claim)) {
                status.setRollbackOnly();
                return false;
            }
            int updated = jdbc.update("""
                    UPDATE teaching_video SET object_ref = ?, subtitle_ref = ?, cover_ref = ?,
                      row_version = row_version + 1, updated_at = NOW(3)
                    WHERE id = ? AND deleted_at IS NULL AND kind = 'FULL'
                      AND render_status = 'SUCCEEDED' AND object_ref = ?
                    """, objectRef, subtitleRef, coverRef, videoId, expectedObjectRef);
            if (updated != 1) status.setRollbackOnly();
            return updated == 1;
        }));
    }

    /** Re-queues a retryable failure and returns the video to QUEUED in the same transaction. */
    public boolean retry(long videoId, String errorCode, Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockVisible(videoId) || !jobs.retryIfCurrent(claim, RETRY_BACKOFF_SECONDS, errorCode)) {
                status.setRollbackOnly();
                return false;
            }
            jdbc.update("""
                    UPDATE teaching_video SET render_status = 'QUEUED', row_version = row_version + 1,
                      updated_at = NOW(3)
                    WHERE id = ? AND deleted_at IS NULL AND render_status = 'RUNNING'
                    """, videoId);
            return true;
        }));
    }

    /** Marks the job terminal (optionally the video as well). A stale generation changes nothing. */
    public boolean fail(long videoId, String errorCode, boolean videoFailed, Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockVisible(videoId) || !jobs.failedIfCurrent(claim, errorCode)) {
                status.setRollbackOnly();
                return false;
            }
            if (videoFailed) {
                jdbc.update("""
                        UPDATE teaching_video SET render_status = 'FAILED', failure_reason = ?,
                          row_version = row_version + 1, updated_at = NOW(3)
                        WHERE id = ? AND deleted_at IS NULL AND render_status IN ('QUEUED', 'RUNNING')
                        """, errorCode, videoId);
            }
            return true;
        }));
    }

    /**
     * Commits the share-check outcome for one rendered revision together with activation/rejection of the pending
     * shares of that same revision.
     */
    public boolean shareChecked(long videoId, int revision, boolean passed, String reason, Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!lockVisible(videoId)) return false;
            boolean job = passed ? jobs.succeededIfCurrent(claim)
                    : jobs.failedIfCurrent(claim, VideoTaskExecutor.boundedCode(reason));
            if (!job) {
                status.setRollbackOnly();
                return false;
            }
            int videoRows = jdbc.update("""
                    UPDATE teaching_video SET share_check = ?, share_checked_revision = ?,
                      row_version = row_version + 1, updated_at = NOW(3)
                    WHERE id = ? AND deleted_at IS NULL AND render_status = 'SUCCEEDED' AND rendered_revision = ?
                    """, passed ? "PASSED" : "REJECTED", revision, videoId, revision);
            if (videoRows != 1) {
                status.setRollbackOnly();
                return false;
            }
            if (passed) {
                jdbc.update("""
                        UPDATE video_share SET status = 'ACTIVE', share_check = 'PASSED', activated_at = NOW(3)
                        WHERE video_id = ? AND status = 'PENDING' AND video_revision = ?
                        """, videoId, revision);
            } else {
                jdbc.update("""
                        UPDATE video_share SET status = 'REJECTED', share_check = 'REJECTED', revoked_at = NOW(3)
                        WHERE video_id = ? AND status = 'PENDING' AND video_revision = ?
                        """, videoId, revision);
            }
            return true;
        }));
    }

    private boolean lockVisible(long id) {
        try {
            return lifecycle.lockParent(PersonalAssetLifecycle.Kind.VIDEO, id).deletedAt() == null
                    && lifecycle.lockVideoRow(id).deletedAt() == null;
        } catch (ApiException missing) {
            if (missing.status == 404) return false;
            throw missing;
        }
    }
}
