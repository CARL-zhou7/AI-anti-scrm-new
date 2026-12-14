package com.aiscam.antiscam.community;

import com.aiscam.antiscam.volunteer.submission.DomainJobRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** One transaction per merge: freeze proposals/reviews and finish the contribution exactly once. */
@Component
public class ContributionMergeApplier {
    private final CommunityRepository community;
    private final ReviewRepository reviews;
    private final DomainJobRepository jobs;
    private final TransactionTemplate transactions;

    public ContributionMergeApplier(CommunityRepository community, ReviewRepository reviews,
                                    DomainJobRepository jobs, PlatformTransactionManager transactions) {
        this.community = community;
        this.reviews = reviews;
        this.jobs = jobs;
        this.transactions = new TransactionTemplate(transactions);
    }

    public void apply(DomainJobRepository.Claim claim, CommunityRepository.ContributionRow contribution,
                      List<ContributionMergeModel.Draft> drafts, boolean unsourced, Instant now) {
        transactions.executeWithoutResult(status -> applyInTransaction(claim, contribution, drafts, unsourced, now));
    }

    private void applyInTransaction(DomainJobRepository.Claim claim, CommunityRepository.ContributionRow contribution,
                                    List<ContributionMergeModel.Draft> drafts, boolean unsourced, Instant now) {
        if (!jobs.succeeded(claim, now)) {
            throw new IllegalStateException("merge lease lost for job " + claim.id());
        }
        List<Long> proposalIds = new ArrayList<>();
        List<Long> reviewIds = new ArrayList<>();
        for (var draft : drafts) {
            String objectKey = "case_version:" + contribution.caseVersionId() + "|" + draft.kind() + "|"
                    + draft.directionKey();
            int revision = reviews.nextRevision(contribution.caseVersionId(), draft.kind(), draft.directionKey());
            String frozenHash = frozenHash(objectKey, revision, draft);
            reviews.supersedeOpen(objectKey, now);
            long proposalId = reviews.insertProposal(contribution.caseVersionId(), contribution.authorId(),
                    contribution.id(), draft, revision, "FROZEN", now);
            long reviewId = reviews.insertReview(contribution.caseVersionId(), proposalId, objectKey, frozenHash,
                    draft, revision, unsourced, now, now.plusSeconds(24 * 60 * 60));
            proposalIds.add(proposalId);
            reviewIds.add(reviewId);
        }
        community.updateContribution(contribution.id(), "SUCCEEDED", null, null, now);
        if (drafts.isEmpty()) {
            community.insertAudit(null, "SYSTEM", "CONTRIBUTION_NO_MATERIAL",
                    "community_contribution:" + contribution.id(), "RUNNING", "SUCCEEDED",
                    "model found no concrete correction or adaptation worth a separate ticket",
                    "merge-" + claim.id(), now);
            return;
        }
        community.insertAudit(null, "SYSTEM", "CONTRIBUTION_MERGED", "community_contribution:" + contribution.id(),
                "RUNNING", "SUCCEEDED", "proposals=" + proposalIds + " reviews=" + reviewIds,
                "merge-" + claim.id(), now);
    }

    /**
     * A model outage never fabricates material and never loses the volunteer's input: the contribution stays in a
     * traceable pending state so an admin can retry it later.
     */
    public void fail(DomainJobRepository.Claim claim, long contributionId, String code, Instant now) {
        transactions.executeWithoutResult(status -> {
            jobs.failed(claim, now, code);
            community.updateContribution(contributionId, "QUEUED", code, null, now);
            community.insertAudit(null, "SYSTEM", "CONTRIBUTION_MERGE_PENDING", "community_contribution:"
                    + contributionId, "RUNNING", "QUEUED", code, "merge-" + claim.id(), now);
        });
    }

    static String frozenHash(String objectKey, int revision, ContributionMergeModel.Draft draft) {
        StringBuilder canonical = new StringBuilder(objectKey).append('|').append(revision).append('|')
                .append(draft.scope()).append('|').append(draft.mergedText()).append('|');
        draft.evidence().stream().map(CommunityViews.Source::id).sorted()
                .forEach(id -> canonical.append(id).append(','));
        canonical.append('|');
        for (var diff : draft.diff()) {
            canonical.append(diff.field()).append('=').append(diff.before()).append("=>").append(diff.after()).append(';');
        }
        canonical.append('|').append(draft.effect()).append('|');
        if (draft.applicableModes() != null) {
            draft.applicableModes().stream().sorted().forEach(mode -> canonical.append(mode).append(','));
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte value : digest) hex.append(String.format("%02x", value));
            return hex.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("cannot freeze review content", ex);
        }
    }
}
