package com.aiscam.antiscam.community;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Background worker for community contribution merges; disabled in tests that drive the executor directly. */
@Component
@ConditionalOnProperty(name = "app.v4.community.worker-enabled", havingValue = "true", matchIfMissing = true)
public class ContributionMergeWorker {
    private final ContributionMergeExecutor executor;

    public ContributionMergeWorker(ContributionMergeExecutor executor) {
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${app.v4.community.merge-poll-ms:2000}",
            initialDelayString = "${app.v4.community.merge-initial-delay-ms:3000}")
    public void poll() {
        try {
            executor.runOnce();
        } catch (RuntimeException ignored) {
            // A failed batch is retried by the lease recovery in the next poll; the job keeps its own state.
        }
    }
}
