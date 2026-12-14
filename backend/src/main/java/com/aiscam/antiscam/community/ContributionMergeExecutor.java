package com.aiscam.antiscam.community;

import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Claims community contribution jobs, calls the merge model outside a transaction and applies drafts atomically. */
@Component
public class ContributionMergeExecutor {
    static final String KIND = "COMMUNITY_MERGE";

    private final DomainJobRepository jobs;
    private final CommunityRepository community;
    private final ContributionMergeModel model;
    private final ContributionMergeApplier applier;
    private final CommunityConfig.ReviewClock clock;
    private final int batch;
    private final int maxAttempts;
    private final long backoffSeconds;

    public ContributionMergeExecutor(DomainJobRepository jobs, CommunityRepository community,
                                     ContributionMergeModel model, ContributionMergeApplier applier,
                                     CommunityConfig.ReviewClock clock,
                                     @Value("${app.v4.community.merge-batch:20}") int batch,
                                     @Value("${app.v4.community.merge-max-attempts:3}") int maxAttempts,
                                     @Value("${app.v4.community.merge-backoff-seconds:15}") long backoffSeconds) {
        this.jobs = jobs;
        this.community = community;
        this.model = model;
        this.applier = applier;
        this.clock = clock;
        this.batch = batch;
        this.maxAttempts = maxAttempts;
        this.backoffSeconds = backoffSeconds;
    }

    public int runOnce() {
        Instant now = clock.now();
        List<DomainJobRepository.Claim> claims = jobs.claim(KIND, batch, now, now.plusSeconds(60));
        int processed = 0;
        for (DomainJobRepository.Claim claim : claims) {
            handle(claim);
            processed++;
        }
        return processed;
    }

    private void handle(DomainJobRepository.Claim claim) {
        Instant now = clock.now();
        long contributionId;
        try {
            contributionId = parseContributionId(claim.payloadRef());
        } catch (RuntimeException ex) {
            community.insertAudit(null, "SYSTEM", "CONTRIBUTION_MERGE_FAILED", "domain_job:" + claim.id(), "QUEUED",
                    "FAILED", "INVALID_PAYLOAD_REF", "merge-" + claim.id(), now);
            jobs.failed(claim, now, "INVALID_PAYLOAD_REF");
            return;
        }
        var contribution = community.contribution(contributionId).orElse(null);
        if (contribution == null) {
            community.insertAudit(null, "SYSTEM", "CONTRIBUTION_MERGE_FAILED", "community_contribution:"
                    + contributionId, "QUEUED", "FAILED", "CONTRIBUTION_MISSING", "merge-" + claim.id(), now);
            jobs.failed(claim, now, "CONTRIBUTION_MISSING");
            return;
        }
        if ("SUCCEEDED".equals(contribution.status()) || "FAILED".equals(contribution.status())) {
            jobs.succeeded(claim, now);
            return;
        }
        var admitted = community.admittedByVersion(contribution.caseVersionId()).orElse(null);
        if (admitted == null) {
            fail(claim, contributionId, "VERSION_NOT_ADMITTED", now);
            return;
        }
        community.updateContribution(contributionId, "RUNNING", null, null, now);
        try {
            // The stored contribution and admitted case were already redacted, but the model boundary re-checks
            // every excerpt - including evidence summaries and their public links - before anything is sent out.
            ContributionMergeModel.Input input = ContributionMergeValidator.safeInput(admitted,
                    contribution.body(), contribution.sourceRefs());
            List<ContributionMergeModel.Draft> drafts = ContributionMergeValidator.validate(model.merge(input),
                    admitted);
            applier.apply(claim, contribution, drafts, admitted.unsourced(), now);
        } catch (MergeFailure failure) {
            retryOrFail(claim, contributionId, failure.code, now);
        } catch (RuntimeException ex) {
            // Never copy model or input text into the traceable failure state.
            retryOrFail(claim, contributionId, "MERGE_FAILED", now);
        }
    }

    private void retryOrFail(DomainJobRepository.Claim claim, long contributionId, String code, Instant now) {
        if (claim.attempts() >= maxAttempts) {
            fail(claim, contributionId, code, now);
            return;
        }
        boolean requeued = jobs.retry(claim, now, now.plusSeconds(backoffSeconds * Math.max(1, claim.attempts())), code);
        if (requeued) {
            community.updateContribution(contributionId, "QUEUED", code, null, now);
            community.insertAudit(null, "SYSTEM", "CONTRIBUTION_MERGE_RETRY", "community_contribution:"
                    + contributionId, "RUNNING", "QUEUED", code, "merge-" + claim.id(), now);
        }
    }

    private void fail(DomainJobRepository.Claim claim, long contributionId, String code, Instant now) {
        applier.fail(claim, contributionId, code, now);
    }

    private static long parseContributionId(String payloadRef) {
        if (payloadRef == null) throw new IllegalArgumentException("missing payload");
        String part = payloadRef.startsWith("contribution:") ? payloadRef.substring("contribution:".length()) : payloadRef;
        return Long.parseLong(part);
    }

    static final class MergeFailure extends RuntimeException {
        final String code;

        MergeFailure(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    static List<ContributionMergeModel.Draft> only(List<ContributionMergeModel.Draft> drafts) {
        return new ArrayList<>(drafts);
    }
}
