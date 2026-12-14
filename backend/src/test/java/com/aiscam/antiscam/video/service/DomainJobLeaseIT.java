package com.aiscam.antiscam.video.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.video.domain.VideoKind;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository.Claim;
import java.util.ArrayList;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MySQL-backed lease contract for slow video jobs. Runs only when {@code VIDEO_IT_DB_URL} points at a disposable
 * schema (the smoke scripts create one); the ordinary unit test run skips it. It proves the database rules the worker
 * relies on: heartbeats extend only the live generation, two scans cannot both win, and a late worker from an expired
 * generation can neither publish nor overwrite the new worker's result.
 */
class DomainJobLeaseIT {
    private static final String KIND = "VIDEO_RENDER";
    private static JdbcTemplate jdbc;
    private static DomainJobRepository jobs;
    private static VideoJobFence fence;
    private static PlatformTransactionManager transactions;

    @BeforeAll
    static void setUp() {
        String url = System.getenv("VIDEO_IT_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "VIDEO_IT_DB_URL is not set; skipping MySQL lease IT");
        DataSource source = new DriverManagerDataSource(url, env("VIDEO_IT_DB_USER", "root"),
                env("VIDEO_IT_DB_PASSWORD", ""));
        jdbc = new JdbcTemplate(source);
        transactions = new DataSourceTransactionManager(source);
        VideoProperties properties = new VideoProperties();
        properties.setLeaseSeconds(60);
        jobs = new DomainJobRepository(jdbc);
        var lifecycle = new PersonalAssetLifecycle(jdbc, new VideoObjectStore(Path.of(System.getProperty("java.io.tmpdir"))));
        fence = new VideoJobFence(jobs, jdbc, properties, transactions, lifecycle);
        jdbc.execute("DROP TABLE IF EXISTS video_share");
        jdbc.execute("DROP TABLE IF EXISTS teaching_video");
        jdbc.execute("DROP TABLE IF EXISTS domain_job");
        jdbc.execute("DROP TABLE IF EXISTS simulation_session");
        jdbc.execute("""
                CREATE TABLE simulation_session (
                  id BIGINT UNSIGNED PRIMARY KEY, user_id BIGINT UNSIGNED NOT NULL, status VARCHAR(16),
                  deleted_at DATETIME(3), purge_at DATETIME(3), deletion_batch VARCHAR(64), delete_origin VARCHAR(16)
                ) ENGINE=InnoDB
                """);
        jdbc.execute("""
                CREATE TABLE domain_job (
                  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                  kind VARCHAR(32) NOT NULL,
                  business_key VARCHAR(128) NOT NULL,
                  payload_ref VARCHAR(128),
                  status VARCHAR(32) NOT NULL,
                  attempts INT UNSIGNED NOT NULL DEFAULT 0,
                  run_after DATETIME(3) NOT NULL,
                  lease_generation INT UNSIGNED NOT NULL DEFAULT 0,
                  lease_until DATETIME(3),
                  last_error_code VARCHAR(64),
                  created_at DATETIME(3) NOT NULL,
                  updated_at DATETIME(3) NOT NULL,
                  PRIMARY KEY (id),
                  UNIQUE KEY uq_domain_job (kind, business_key),
                  KEY ix_domain_job_due (status, run_after)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE teaching_video (
                  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                  session_id BIGINT UNSIGNED NOT NULL,
                  owner_id BIGINT UNSIGNED NOT NULL,
                  kind VARCHAR(16) NOT NULL,
                  rendered_revision INT UNSIGNED NOT NULL,
                  render_status VARCHAR(16) NOT NULL,
                  snapshot_ref VARCHAR(255) NOT NULL,
                  snapshot_hash BINARY(32) NOT NULL,
                  object_ref VARCHAR(255),
                  subtitle_ref VARCHAR(255),
                  cover_ref VARCHAR(255),
                  share_check VARCHAR(16) NOT NULL,
                  share_checked_revision INT UNSIGNED,
                  label VARCHAR(64) NOT NULL,
                  failure_reason VARCHAR(64),
                  row_version INT UNSIGNED NOT NULL DEFAULT 0,
                  deleted_at DATETIME(3),
                  purge_at DATETIME(3),
                  deletion_batch VARCHAR(64),
                  delete_origin VARCHAR(16),
                  created_at DATETIME(3) NOT NULL,
                  updated_at DATETIME(3) NOT NULL,
                  PRIMARY KEY (id),
                  UNIQUE KEY uq_teaching_video_session (session_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE video_share (
                  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                  video_id BIGINT UNSIGNED NOT NULL,
                  token_hash BINARY(32) NOT NULL,
                  token_nonce BINARY(16) NOT NULL,
                  video_revision INT UNSIGNED NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  share_check VARCHAR(16) NOT NULL,
                  created_at DATETIME(3) NOT NULL,
                  activated_at DATETIME(3),
                  revoked_at DATETIME(3),
                  PRIMARY KEY (id),
                  UNIQUE KEY uq_video_share_token (token_hash)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM video_share");
        jdbc.update("DELETE FROM teaching_video");
        jdbc.update("DELETE FROM domain_job");
        jdbc.update("DELETE FROM simulation_session");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private long enqueue(String businessKey) {
        return jobs.enqueue(KIND, businessKey, "snapshot/1.json", java.time.Instant.now());
    }

    private long video(long sessionId) {
        jdbc.update("INSERT INTO simulation_session(id, user_id, status) VALUES (?, 1, 'FINISHED')", sessionId);
        jdbc.update("""
                INSERT INTO teaching_video
                (session_id, owner_id, kind, rendered_revision, render_status, snapshot_ref, snapshot_hash,
                 share_check, label, created_at, updated_at)
                VALUES (?, 1, 'FULL', 1, 'QUEUED', 'snapshot/1.json', UNHEX(SHA2('snapshot', 256)), 'PENDING',
                        'AI 模拟', NOW(3), NOW(3))
                """, sessionId);
        Long id = jdbc.queryForObject("SELECT id FROM teaching_video WHERE session_id = ?", Long.class, sessionId);
        return id == null ? 0 : id;
    }

    private Claim claimOne() {
        List<Claim> claims = claim(KIND, 1, 60);
        assertThat(claims).hasSize(1);
        return claims.get(0);
    }

    /** Mirrors the transactional boundary Spring gives the repository: select-for-update must lock until update. */
    private List<Claim> claim(String kind, int limit, long leaseSeconds) {
        return new TransactionTemplate(transactions).execute(status -> jobs.claim(kind, limit, leaseSeconds));
    }

    @Test
    void layoutUpgradeReplacesOnlyTheMediaAfterAValidClaim() {
        long videoId = video(991);
        String key = "video:" + videoId;
        String kind = VideoTaskExecutor.UPGRADE_KIND;
        String original = "videos/991/r1/g1/final.mp4";
        String upgraded = "videos/991/r1/layout3/upgrade-g2/final.mp4";
        jdbc.update("""
                UPDATE teaching_video SET render_status='SUCCEEDED', share_check='PASSED',
                  share_checked_revision=1, object_ref=? WHERE id=?
                """, original, videoId);
        jobs.enqueue(kind, key, "snapshot/1.json", java.time.Instant.now());
        var stale = claim(kind, 1, 60).getFirst();
        jdbc.update("UPDATE domain_job SET lease_until=DATE_SUB(NOW(3), INTERVAL 1 SECOND) WHERE id=?", stale.id());
        var current = claim(kind, 1, 60).getFirst();
        assertThat(fence.replaceLayout(videoId, original, "late.mp4", "late.srt", "late.png", stale)).isFalse();
        assertThat(fence.replaceLayout(videoId, "another.mp4", upgraded, "new.srt", "new.png", current)).isFalse();
        assertThat(jobs.status(kind, key)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT object_ref FROM teaching_video WHERE id=?", String.class, videoId))
                .isEqualTo(original);
        assertThat(fence.replaceLayout(videoId, original, upgraded, "new.srt", "new.png", current)).isTrue();
        assertThat(jobs.status(kind, key)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT object_ref FROM teaching_video WHERE id=?", String.class, videoId))
                .isEqualTo(upgraded);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM teaching_video WHERE id=? AND render_status='SUCCEEDED'
                  AND rendered_revision=1 AND share_checked_revision=1 AND share_check='PASSED'
                """, Integer.class, videoId)).isEqualTo(1);
    }


    @Test
    void heartbeatKeepsTheCurrentGenerationAndPreventsASecondClaim() {
        enqueue("video:1:rev1");
        Claim claim = claimOne();
        long videoId = video(101);

        assertThat(fence.begin(videoId, claim)).isTrue();
        assertThat(jobs.renew(claim, 60)).isTrue();
        // A second scan (same or another JVM) cannot claim a job whose lease is live.
        assertThat(claim(KIND, 5, 60)).isEmpty();
        assertThat(fence.complete(videoId, 1, VideoKind.FULL, "snapshot/1.json", "videos/1/r1/g1/final.mp4",
                "videos/1/r1/g1/final.srt", "videos/1/r1/g1/cover.png", claim)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM domain_job WHERE kind = ? AND business_key = ?",
                String.class, KIND, "video:1:rev1")).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT object_ref FROM teaching_video WHERE id = ?", String.class, videoId))
                .isEqualTo("videos/1/r1/g1/final.mp4");
        assertThat(jdbc.queryForObject("SELECT status FROM domain_job WHERE kind = 'VIDEO_SHARE_CHECK'",
                String.class)).isEqualTo("QUEUED");
    }

    @Test
    void twoConcurrentScansCannotBothClaimTheSameJob() throws Exception {
        enqueue("video:2:rev1");
        int workers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<Claim>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return claim(KIND, 1, 60);
                }));
            }
            start.countDown();
            int claimed = 0;
            for (Future<List<Claim>> future : futures) claimed += future.get(30, TimeUnit.SECONDS).size();
            assertThat(claimed).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT lease_generation FROM domain_job WHERE kind = ?", Integer.class, KIND))
                .isEqualTo(1);
    }

    @Test
    void expiredGenerationIsTakenOverAndItsLateWritesAreRejected() {
        long jobId = enqueue("video:3:rev1");
        long videoId = video(103);
        Claim stale = claimOne();
        assertThat(fence.begin(videoId, stale)).isTrue();

        // Simulate an encoder whose heartbeat stopped: the lease is already past.
        jdbc.update("UPDATE domain_job SET lease_until = DATE_SUB(NOW(3), INTERVAL 1 SECOND) WHERE id = ?", jobId);
        assertThat(jobs.renew(stale, 60)).isFalse();

        Claim fresh = claimOne();
        assertThat(fresh.generation()).isEqualTo(stale.generation() + 1);
        assertThat(fresh.id()).isEqualTo(jobId);
        assertThat(fence.begin(videoId, fresh)).isTrue();

        // The old worker wakes up late. Every write it attempts must be a no-op and must not touch job or video.
        assertThat(jobs.renew(stale, 60)).isFalse();
        assertThat(jobs.succeededIfCurrent(stale)).isFalse();
        assertThat(jobs.retryIfCurrent(stale, 15, "OLD_RETRY")).isFalse();
        assertThat(jobs.failedIfCurrent(stale, "OLD_FAIL")).isFalse();
        assertThat(fence.complete(videoId, 1, VideoKind.FULL, "snapshot/1.json", "videos/old.mp4", "videos/old.srt",
                "videos/old.png", stale)).isFalse();
        assertThat(fence.retry(videoId, "OLD_RETRY", stale)).isFalse();
        assertThat(fence.fail(videoId, "OLD_FAIL", true, stale)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM domain_job WHERE id = ?", String.class, jobId))
                .isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT lease_generation FROM domain_job WHERE id = ?", Integer.class, jobId))
                .isEqualTo(fresh.generation());

        // The new worker finishes normally and only its references become visible.
        assertThat(fence.complete(videoId, 1, VideoKind.FULL, "snapshot/1.json", "videos/3/r1/g2/final.mp4",
                "videos/3/r1/g2/final.srt", "videos/3/r1/g2/cover.png", fresh)).isTrue();
        assertThat(jdbc.queryForObject("SELECT object_ref FROM teaching_video WHERE id = ?", String.class, videoId))
                .isEqualTo("videos/3/r1/g2/final.mp4");
        // A duplicate late success cannot overwrite the published cut.
        assertThat(fence.complete(videoId, 1, VideoKind.FULL, "snapshot/1.json", "videos/old.mp4", "videos/old.srt",
                "videos/old.png", stale)).isFalse();
        assertThat(jdbc.queryForObject("SELECT object_ref FROM teaching_video WHERE id = ?", String.class, videoId))
                .isEqualTo("videos/3/r1/g2/final.mp4");
    }

    @Test
    void cancelledJobCannotBeRevivedByALateHeartbeat() {
        enqueue("video:4:rev1");
        Claim claim = claimOne();
        long videoId = video(104);
        assertThat(fence.begin(videoId, claim)).isTrue();
        jdbc.update("UPDATE domain_job SET status = 'CANCELLED', lease_until = NULL WHERE id = ?", claim.id());
        assertThat(jobs.renew(claim, 60)).isFalse();
        assertThat(jobs.succeededIfCurrent(claim)).isFalse();
        assertThat(fence.complete(videoId, 1, VideoKind.FULL, "snapshot/1.json", "videos/4/final.mp4",
                "videos/4/final.srt", "videos/4/cover.png", claim)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM domain_job WHERE id = ?", String.class, claim.id()))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT render_status FROM teaching_video WHERE id = ?", String.class, videoId))
                .isEqualTo("RUNNING");
    }
}
