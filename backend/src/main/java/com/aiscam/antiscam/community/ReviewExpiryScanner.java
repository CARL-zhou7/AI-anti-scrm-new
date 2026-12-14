package com.aiscam.antiscam.community;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reentrant 24h expiry scan; every settlement is one locked decision and one audit record. */
@Component
@ConditionalOnProperty(name = "app.v4.community.worker-enabled", havingValue = "true", matchIfMissing = true)
public class ReviewExpiryScanner {
    private final ReviewService reviews;
    private final int batch;

    public ReviewExpiryScanner(ReviewService reviews,
                               @Value("${app.v4.community.expiry-batch:50}") int batch) {
        this.reviews = reviews;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString = "${app.v4.community.expiry-poll-ms:5000}",
            initialDelayString = "${app.v4.community.expiry-initial-delay-ms:3500}")
    public void poll() {
        try {
            runOnce();
        } catch (RuntimeException ignored) {
            // The next scan retries; settlement itself is idempotent per review row.
        }
    }

    public int runOnce() {
        return reviews.settleDue(batch);
    }
}
