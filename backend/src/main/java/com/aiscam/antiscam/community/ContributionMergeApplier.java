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
    private final CommunityWorkflowRepository workflow;
    private final TransactionTemplate transactions;

    public ContributionMergeApplier(CommunityRepository community, ReviewRepository reviews,
                                    DomainJobRepository jobs, PlatformTransactionManager transactions, CommunityWorkflowRepository workflow) {
        this.community = community;
        this.reviews = reviews;
        this.jobs = jobs;
        this.workflow = workflow;
        this.transactions = new TransactionTemplate(transactions);
    }

    public void apply(DomainJobRepository.Claim claim, CommunityRepository.ContributionRow contribution,
                      List<ContributionMergeModel.Draft> drafts, boolean unsourced, String baseText, Instant now) {
        transactions.executeWithoutResult(status -> applyInTransaction(claim, contribution, drafts, unsourced, baseText, now));
    }

    private void applyInTransaction(DomainJobRepository.Claim claim, CommunityRepository.ContributionRow contribution,
                                    List<ContributionMergeModel.Draft> drafts, boolean unsourced, String baseText, Instant now) {
        if (!jobs.succeeded(claim, now)) {
            throw new IllegalStateException("merge lease lost for job " + claim.id());
        }
        List<Long> proposalIds = new ArrayList<>();
        List<Long> reviewIds = new ArrayList<>();
        boolean duplicate = false;
        boolean forkSuggested = false;
        var proposal = workflow.proposal(contribution.id());
        String action = proposal == null ? "AMEND" : proposal.data().intent();
        if ("QUESTION".equals(action)) action = "AMEND";
        if (proposal != null && proposal.data().revisesId() != null && proposal.data().rechecksKind() == null && !drafts.isEmpty()) {
            reviews.supersedeContribution(Long.parseLong(proposal.data().revisesId()), now);
        }
        workflow.lockTopic(contribution.topicId());
        Long draftBranch = proposal == null ? null : proposal.draftBranchId();
        if ("FORK".equals(action) && !drafts.isEmpty() && draftBranch == null) {
            draftBranch = workflow.createBranch(contribution.topicId(), proposal.baseRevisionId(), proposal.data().title(),
                    proposal.data().reason() == null ? contribution.body() : proposal.data().reason(), contribution.authorId(), now);
            workflow.setDraftBranch(contribution.id(), draftBranch);
        }
        for (var draft : drafts) {
            if ("AMEND".equals(action) && proposal != null && proposal.data().revisesId() == null
                    && proposal.data().jointIds().isEmpty()) {
                Long existing = workflow.duplicate(proposal.branchId(), proposal.baseRevisionId(), draft);
                if (existing != null && existing != contribution.id()) {
                    workflow.linkRelated(contribution.id(), existing);
                    duplicate = true;
                    continue;
                }
            }
            if ("AMEND".equals(action) && "ADAPTATION".equals(draft.kind()) && proposal != null) {
                Long alternative = workflow.overlappingAdaptation(proposal.branchId(), proposal.baseRevisionId(),
                        contribution.id(), baseText, draft.mergedText());
                if (alternative != null) {
                    workflow.linkRelated(contribution.id(), alternative);
                    workflow.linkRelated(alternative, contribution.id());
                    var assessment = draft.assessment();
                    List<String> disputes = new ArrayList<>(assessment.disputes());
                    disputes.add("与提议 #"+alternative+" 修改了重叠的段落。若情节无法共存，可分别从同一父版本发起建支评议。");
                    draft = new ContributionMergeModel.Draft(draft.kind(),draft.scope(),draft.directionKey(),draft.mergedText(),
                            draft.evidence(),draft.diff(),draft.effect(),draft.applicableModes(),
                            new ContributionMergeModel.Assessment(assessment.verification(),assessment.summary(),List.copyOf(disputes),
                                    assessment.webSources(),assessment.webSearched(),assessment.baseReviewId(),assessment.searchStatus()));
                    forkSuggested = true;
                }
            }
            String effect = switch (action) {
                case "FORK" -> "从评议展示的父版本建立此分支，保留该方案作为分支首版";
                case "INITIAL" -> "将这份脱敏案例确认为主分支的创作基础";
                default -> "在目标分支采纳票面展示的修改。"+draft.effect();
            };
            draft = new ContributionMergeModel.Draft(draft.kind(), draft.scope(), draft.directionKey(), draft.mergedText(),
                    draft.evidence(), draft.diff(), effect, draft.applicableModes(), draft.assessment());
            String objectKey = "contribution:" + contribution.id() + "|" + draft.kind() + "|" + draft.directionKey();
            int revision = reviews.nextRevision(contribution.caseVersionId(), draft.kind(), draft.directionKey());
            String frozenHash = frozenHash(objectKey + "|" + action + "|" + (proposal == null ? "" :
                    proposal.branchId() + "|" + proposal.baseRevisionId() + "|" + draftBranch), revision, draft);
            long proposalId = reviews.insertProposal(contribution.caseVersionId(), contribution.authorId(),
                    contribution.id(), draft, revision, "FROZEN", now);
            long reviewId = reviews.insertReview(contribution.caseVersionId(), proposalId, objectKey, frozenHash,
                    draft, revision, unsourced, now, now.plusSeconds(24 * 60 * 60), "FORK".equals(action) ? 60 : 80);
            workflow.freeze(reviewId, draft);
            if (proposal != null) {
                workflow.bind(reviewId, action, proposal.branchId(), proposal.baseRevisionId(), draftBranch, baseText);
                workflow.linkContributions(proposalId, contribution.id(), proposal.data().jointIds());
                workflow.notifyCaseMembers(contribution.topicId(), reviewId, "CANDIDATE", now);
            } else {
                workflow.notifyMembers(contribution.topicId(), reviewId, "CANDIDATE", now);
            }
            proposalIds.add(proposalId);
            reviewIds.add(reviewId);
        }
        community.updateContribution(contribution.id(), "SUCCEEDED", null, null, now);
        boolean question = proposal != null && "QUESTION".equals(proposal.data().intent());
        boolean linkedOnly = duplicate && reviewIds.isEmpty();
        workflow.assessment(contribution.id(), question ? "QUESTION" : linkedOnly ? "DUPLICATE" : drafts.isEmpty() ? "NO_CHANGE" : "CANDIDATE_CREATED",
                question ? "问题已公开，可以在提议讨论中征集方案。" : linkedOnly ? "相同内容与依据已在独立评议中，已关联原提议。"
                        : forkSuggested ? "两项教学改编的修改范围重叠，建议比较两个方案并考虑独立分支。"
                        : drafts.isEmpty() ? "本次没有可应用的具体修改，未生成候选。"
                        : "候选已生成并通知成员，请查看核验说明、争议和修改对照后投票。");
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

    public void block(DomainJobRepository.Claim claim, long contributionId, String code, String reason, Instant now) {
        transactions.executeWithoutResult(status -> {
            if (!jobs.succeeded(claim, now)) throw new IllegalStateException("merge lease lost");
            community.updateContribution(contributionId, "FAILED", code, null, now);
            workflow.assessment(contributionId, code, reason);
            community.insertAudit(null, "SYSTEM", code, "community_contribution:" + contributionId,
                    "RUNNING", "FAILED", "内容审核未放行，具体原因见脱敏审核记录", "merge-" + claim.id(), now);
        });
    }

    /**
     * A model outage never fabricates material and never loses the volunteer's input: the contribution stays in a
     * traceable pending state so an admin can retry it later.
     */
    public void fail(DomainJobRepository.Claim claim, long contributionId, String code, Instant now) {
        transactions.executeWithoutResult(status -> {
            if (!jobs.failed(claim, now, code)) return;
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
        canonical.append('|').append(draft.effect()).append('|').append(draft.evidence()).append('|');
        canonical.append(draft.assessment()).append('|');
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
