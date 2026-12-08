package com.aiscam.antiscam.volunteer.submission;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls the leased checks. Disabled in tests that drive {@link CaseCheckExecutor#runOnce()} explicitly, so assertions
 * cannot race a background worker.
 */
@Component
@ConditionalOnProperty(name = "app.v4.case-check.worker-enabled", havingValue = "true", matchIfMissing = true)
class CaseCheckWorker {
    private final CaseCheckExecutor executor;

    CaseCheckWorker(CaseCheckExecutor executor) {
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${app.v4.case-check.poll-ms:2000}",
            initialDelayString = "${app.v4.case-check.initial-delay-ms:3000}")
    void poll() {
        try {
            executor.runOnce();
        } catch (RuntimeException ignored) {
            // The next poll recovers expired leases; one bad batch must not stop the scheduler.
        }
    }
}
