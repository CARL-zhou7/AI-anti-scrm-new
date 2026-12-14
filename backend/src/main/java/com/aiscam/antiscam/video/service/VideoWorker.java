package com.aiscam.antiscam.video.service;

import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Polls the shared domain job table for due video jobs. Disable in unit tests with {@code app.video.worker-enabled=false}. */
@Component
@ConditionalOnProperty(name = "app.video.worker-enabled", havingValue = "true", matchIfMissing = true)
public class VideoWorker {
    private static final Logger log = LoggerFactory.getLogger(VideoWorker.class);

    private final VideoTaskExecutor executor;
    private final AtomicBoolean scanning = new AtomicBoolean(false);

    public VideoWorker(VideoTaskExecutor executor) {
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${app.video.poll-ms:2000}", initialDelayString = "${app.video.initial-delay-ms:3000}")
    public void poll() {
        // A long FFmpeg run can overlap the next scheduled tick. Skip that tick instead of starting a second scan in
        // this JVM; cross-process duplicates are prevented by the database claim itself.
        if (!scanning.compareAndSet(false, true)) return;
        try {
            executor.runOnce();
        } catch (RuntimeException failure) {
            log.error("video worker poll failed", failure);
        } finally {
            scanning.set(false);
        }
    }
}
