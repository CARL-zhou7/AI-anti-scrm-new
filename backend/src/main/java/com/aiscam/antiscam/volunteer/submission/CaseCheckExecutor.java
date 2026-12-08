package com.aiscam.antiscam.volunteer.submission;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Runs the two leased checks. Model output never bypasses the lease fence: only the worker holding the current
 * generation may mark a job complete and change the topic.
 */
@Service
public class CaseCheckExecutor {
    private final DomainJobRepository jobs;
    private final CaseReviewService reviews;
    private final CaseReviewRepository snapshots;
    private final CaseCheckModel model;
    private final SubmissionRepository cases;
    private final EntityManager em;
    private final int batch;
    private final long backoffSeconds;

    CaseCheckExecutor(DomainJobRepository jobs, CaseReviewService reviews, CaseReviewRepository snapshots,
                      CaseCheckModel model, SubmissionRepository cases, EntityManager em,
                      @Value("${app.v4.case-check.batch:10}") int batch,
                      @Value("${app.v4.case-check.retry-backoff-seconds:15}") long backoffSeconds) {
        this.jobs = jobs;
        this.reviews = reviews;
        this.snapshots = snapshots;
        this.model = model;
        this.cases = cases;
        this.em = em;
        this.batch = Math.max(1, Math.min(batch, 50));
        this.backoffSeconds = Math.max(1, backoffSeconds);
    }

    /** Claims and processes one batch of both check kinds; worker and integration tests call this directly. */
    public int runOnce() {
        return process("CONTENT") + process("COMPLETENESS");
    }

    private int process(String kind) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        int handled = 0;
        for (var claim : jobs.claim(kind, batch, now, now.plusSeconds(90))) {
            handled++;
            try {
                Long versionId = ref(claim.payloadRef());
                if (versionId == null || (em.find(CaseVersion.class, versionId)) == null) {
                    reviews.fail(claim, "VERSION_MISSING", "投稿版本不存在");
                    continue;
                }
                CaseVersion version = em.find(CaseVersion.class, versionId);
                var sources = cases.evidence(version).stream()
                        .map(e -> new CaseCheckModel.Evidence(e.sourceType, e.privateQuote)).toList();
                if ("CONTENT".equals(kind)) {
                    reviews.completeContent(claim, model.content(version.privateText, sources));
                } else {
                    CaseTopic topic = em.find(CaseTopic.class, version.topicId);
                    int round = Math.min(5, (topic == null ? 0 : topic.followupCount) + 1);
                    reviews.completeCompleteness(claim, model.completeness(version.privateText, sources,
                            snapshots.answers(version.id), round));
                }
            } catch (CaseCheckFailure failure) {
                retryOrFail(claim, failure.retryable(), failure.code(), failure.getMessage());
            } catch (RuntimeException failure) {
                retryOrFail(claim, true, "CHECK_FAILED", failure.getMessage());
            }
        }
        return handled;
    }

    private void retryOrFail(DomainJobRepository.Claim claim, boolean retryable, String code, String message) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (retryable && claim.attempts() < 3) {
            jobs.retry(claim, now, now.plusSeconds(backoffSeconds * claim.attempts()), code);
        } else {
            reviews.fail(claim, code, message == null ? "" : message);
        }
    }

    static Long ref(String value) {
        if (value == null || !value.matches("case_version:[1-9][0-9]{0,19}")) return null;
        try { return Long.parseLong(value.substring("case_version:".length())); }
        catch (NumberFormatException ex) { return null; }
    }
}
