package com.aiscam.antiscam.volunteer.submission;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.v4.transcription.worker-enabled", havingValue = "true", matchIfMissing = true)
class VoiceTranscriptWorker {
    private final VoiceTranscriptExecutor executor;

    VoiceTranscriptWorker(VoiceTranscriptExecutor executor) {
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${app.v4.transcription.poll-ms:3000}",
            initialDelayString = "${app.v4.transcription.initial-delay-ms:4000}")
    void poll() {
        try {
            executor.runOnce();
        } catch (RuntimeException ignored) {
            // Expired leases are recovered on the next poll.
        }
    }
}
