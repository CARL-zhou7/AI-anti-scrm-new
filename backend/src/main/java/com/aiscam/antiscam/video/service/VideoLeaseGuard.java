package com.aiscam.antiscam.video.service;

import com.aiscam.antiscam.config.VideoProperties;
import com.aiscam.antiscam.video.VideoException;
import com.aiscam.antiscam.volunteer.submission.DomainJobRepository.Claim;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps one claimed video job alive while a slow encode is running.
 *
 * <p>The heartbeat runs on its own daemon thread, so a blocking FFmpeg call can never delay it. It only calls
 * {@link VideoJobFence#renew(Claim)}; a failed renewal (expired lease, replaced generation or cancelled job) flips the
 * guard to invalid and the render path stops at its next checkpoint instead of overwriting a newer worker's result.
 */
final class VideoLeaseGuard implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(VideoLeaseGuard.class);

    private final VideoJobFence fence;
    private final Claim claim;
    private final long intervalMs;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "video-lease-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean valid = new AtomicBoolean(true);
    private ScheduledFuture<?> heartbeat;

    VideoLeaseGuard(VideoJobFence fence, Claim claim, VideoProperties properties) {
        this.fence = fence;
        this.claim = claim;
        long leaseMs = Math.max(1_000, properties.getLeaseSeconds() * 1_000);
        this.intervalMs = Math.max(250, Math.min(5_000, leaseMs / 3));
    }

    void start() {
        heartbeat = scheduler.scheduleAtFixedRate(this::beat, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    void requireValid() {
        if (!valid.get()) throw new VideoException("LEASE_LOST");
    }

    boolean stillValid() {
        return valid.get();
    }

    private void beat() {
        if (!valid.get()) return;
        try {
            if (!fence.renew(claim)) {
                valid.set(false);
                log.info("video job lease lost job={} generation={}", claim.id(), claim.generation());
            }
        } catch (RuntimeException failure) {
            // A transient database error must not silently invalidate the guard; the next beat retries.
            log.warn("video lease heartbeat failed job={} generation={}", claim.id(), claim.generation(), failure);
        }
    }

    @Override
    public void close() {
        if (heartbeat != null) heartbeat.cancel(false);
        scheduler.shutdownNow();
    }
}
