package com.aiscam.antiscam.community;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reentrant admission scan: an eligible revision is admitted without needing a fresh user request. */
@Component
@ConditionalOnProperty(name = "app.v4.community.worker-enabled", havingValue = "true", matchIfMissing = true)
public class CommunityAdmissionScanner {
    private final CommunityRepository community;
    private final CommunityAdmissionService admission;
    private final int batch;

    public CommunityAdmissionScanner(CommunityRepository community, CommunityAdmissionService admission,
                                     @Value("${app.v4.community.admission-batch:100}") int batch) {
        this.community = community;
        this.admission = admission;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString = "${app.v4.community.admission-poll-ms:5000}",
            initialDelayString = "${app.v4.community.admission-initial-delay-ms:4000}")
    public void poll() {
        try {
            runOnce();
        } catch (RuntimeException ignored) {
            // Next poll retries; per-topic admission is idempotent.
        }
    }

    public int runOnce() {
        int admitted = 0;
        for (var candidate : community.admissionCandidates(batch)) {
            if (admission.tryAdmit(candidate.topicId(), candidate.versionId())) {
                admitted++;
            }
        }
        for (var candidate : community.deferredRevisionCandidates(batch)) {
            admission.noteRevisionDeferred(candidate.topicId(), candidate.versionId());
        }
        return admitted;
    }
}
