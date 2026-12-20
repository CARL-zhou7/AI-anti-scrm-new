package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ErrorDetail;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.SignedCursor;
import com.aiscam.antiscam.volunteer.MembershipRepository;
import com.aiscam.antiscam.volunteer.submission.SubmissionAccess;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Frozen fact/adaptation reviews: independent votes, one settlement per object, immutable tally snapshots. */
@Service
public class ReviewService {
    public record VoteInput(String frozenHash, String position) {}

    private static final String SCOPE = "COMMUNITY_REVIEWS|openedAtDesc,idDesc";
    private static final long WINDOW_HOURS = 24;

    private final SubmissionAccess access;
    private final MembershipRepository memberships;
    private final CommunityRepository community;
    private final ReviewRepository reviews;
    private final CommunityWorkflowRepository workflow;
    private final SignedCursor cursors = new SignedCursor();
    private final ObjectMapper mapper;
    private final CommunityConfig.ReviewClock clock;
    private final TransactionTemplate transactions;

    public ReviewService(SubmissionAccess access, MembershipRepository memberships, CommunityRepository community,
                         ReviewRepository reviews, ObjectMapper mapper, CommunityConfig.ReviewClock clock,
                         PlatformTransactionManager transactions, CommunityWorkflowRepository workflow) {
        this.access = access;
        this.memberships = memberships;
        this.community = community;
        this.reviews = reviews;
        this.workflow = workflow;
        this.mapper = mapper;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactions);
        this.transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(readOnly = true)
    public CommunityViews.ReviewPage list(Account account, String id, String versionId, String cursor, int limit) {
        access.account(account, false, true);
        long topicId = CommunityService.parseId(id);
        var admitted = community.admittedByTopic(topicId).orElseThrow(ApiException::notFound);
        long target = admitted.sourceVersionId();
        if (versionId != null) {
            target = CommunityService.parseId(versionId);
            if (target != admitted.sourceVersionId()) throw ApiException.notFound();
        }
        if (limit < 1 || limit > 100) throw new ApiException(400, "INVALID_REQUEST", "分页大小必须在 1 到 100 之间");
        String scope = SCOPE + "|" + target;
        Instant before = null;
        long beforeId = 0;
        if (cursor != null && !cursor.isBlank()) {
            String[] key = cursors.decode(scope, account.id(), cursor)
                    .orElseThrow(ApiException::invalidCursor).split(":");
            before = Instant.ofEpochMilli(Long.parseLong(key[0]));
            beforeId = Long.parseLong(key[1]);
        }
        var rows = reviews.listByCaseVersion(target, before, beforeId, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            next = cursors.encode(scope, account.id(), last.openedAt().toEpochMilli() + ":" + last.id());
        }
        long viewer = Long.parseLong(account.id());
        return new CommunityViews.ReviewPage(rows.stream().limit(limit)
                .map(row -> view(row, viewer)).toList(), next);
    }

    @Transactional(readOnly = true)
    public CommunityViews.ReviewView get(Account account, String id) {
        long viewer = access.account(account, false, true);
        long reviewId = CommunityService.parseId(id);
        var row = reviews.find(reviewId).filter(candidate -> community.admittedVersionExists(
                candidate.caseVersionId())).orElseThrow(ApiException::notFound);
        return view(row, viewer);
    }

    /** Applies a vote and, in the same locked transaction, settles at the 24h boundary when enough votes exist. */
    public CommunityViews.ReviewView vote(Account account, String id, JsonNode body) {
        long reviewId = CommunityService.parseId(id);
        VoteInput input = parseVote(body);
        Outcome outcome = transactions.execute(status -> {
            // The live account and membership re-check runs inside the vote transaction, together with the
            // review row lock, so a suspension or an account change cannot race the vote it authorizes.
            long userId = access.account(account, true, true);
            var membership = memberships.current(userId)
                    .filter(state -> "ACTIVE".equals(state.getStatus()))
                    .orElseThrow(() -> new ApiException(403, "FORBIDDEN", "需要有效的志愿者资格"));
            return voteInTransaction(reviewId, userId, membership.getVersion(), input);
        });
        if (outcome == null) throw new IllegalStateException("vote transaction returned no outcome");
        if (outcome.lateRejected) {
            throw new ApiException(409, "STATE_CONFLICT", "评议已足额并完成结算，不接受迟到改票");
        }
        return outcome.view;
    }

    private Outcome voteInTransaction(long reviewId, long userId, long membershipVersion, VoteInput input) {
        Instant now = clock.now();
        var row = reviews.lock(reviewId).orElseThrow(ApiException::notFound);
        if (!community.admittedVersionExists(row.caseVersionId())) throw ApiException.notFound();
        if (!"OPEN".equals(row.status())) {
            throw new ApiException(409, "STATE_CONFLICT", "评议已结束");
        }
        if (!row.frozenHash().equals(input.frozenHash())) {
            throw new ApiException(409, "VERSION_CONFLICT", "评议对象已变化，请刷新后重试",
                    new ErrorDetail(List.of(), null, row.rowVersion() + 1));
        }
        var before = reviews.counts(reviewId);
        boolean expired = !now.isBefore(row.eligibleAt());
        if (expired && before.valid() >= row.minVoters() && settle(row, now)) {
            return new Outcome(null, true);
        }
        var prior = reviews.vote(reviewId, userId);
        if (prior.isPresent() && prior.get().invalidatedAt() != null) {
            throw new ApiException(403, "FORBIDDEN", "该票已被作废，不能再次投票");
        }
        reviews.upsertVote(reviewId, userId, membershipVersion, input.position(), now);
        var after = reviews.counts(reviewId);
        if (!now.isBefore(row.eligibleAt()) && after.valid() >= row.minVoters()) {
            settle(row, now);
        }
        return new Outcome(view(reviews.find(reviewId).orElseThrow(), userId), false);
    }

    /**
     * Withdrawal keeps the 24h/settlement rules untouched: only an OPEN review accepts it, a vote already locked
     * for settlement by the expiry threshold cannot be withdrawn, and the deleted row stops counting towards valid
     * votes and the 7-day heat immediately.
     */
    public CommunityViews.ReviewView withdrawVote(Account account, String id, JsonNode body) {
        long reviewId = CommunityService.parseId(id);
        String frozenHash = parseFrozenHash(body);
        return transactions.execute(status -> {
            long userId = access.account(account, true, true);
            memberships.current(userId).filter(state -> "ACTIVE".equals(state.getStatus()))
                    .orElseThrow(() -> new ApiException(403, "FORBIDDEN", "需要有效的志愿者资格"));
            Instant now = clock.now();
            var row = reviews.lock(reviewId).orElseThrow(ApiException::notFound);
            if (!community.admittedVersionExists(row.caseVersionId())) throw ApiException.notFound();
            if (!"OPEN".equals(row.status())) {
                throw new ApiException(409, "STATE_CONFLICT", "评议已结束，不能撤回投票");
            }
            if (!row.frozenHash().equals(frozenHash)) {
                throw new ApiException(409, "VERSION_CONFLICT", "评议对象已变化，请刷新后重试",
                        new ErrorDetail(List.of(), null, row.rowVersion() + 1));
            }
            if (!now.isBefore(row.eligibleAt()) && reviews.counts(reviewId).valid() >= row.minVoters()
                    && workflow.canSettle(workflow.binding(row.id()))) {
                throw new ApiException(409, "STATE_CONFLICT", "评议已足额，不接受撤票");
            }
            reviews.deleteVote(reviewId, userId);
            return view(reviews.find(reviewId).orElseThrow(), userId);
        });
    }

    private record Outcome(CommunityViews.ReviewView view, boolean lateRejected) {}

    public boolean settleExpired(long reviewId) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            Instant now = clock.now();
            var row = reviews.lock(reviewId).orElse(null);
            if (row == null || !"OPEN".equals(row.status()) || now.isBefore(row.eligibleAt())) return false;
            return settle(row, now);
        }));
    }

    /** Reentrant expiry settlement used by the scanner: no request is needed after the 24h window elapses. */
    public int settleDue(int limit) {
        int settled = 0;
        for (long reviewId : reviews.dueSettlements(clock.now(), limit)) {
            if (settleExpired(reviewId)) settled++;
        }
        return settled;
    }

    /** Voiding keeps the original tally snapshot untouched; a settled decision is never rewritten. */
    @Transactional
    public boolean invalidateVote(long reviewId, long voterId, String reason) {
        return invalidateVote(null, reviewId, voterId, reason);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public boolean invalidateVote(Account account, long reviewId, long voterId, String reason) {
        Long admin = null;
        if (account != null) {
            admin = CommunityService.parseId(account.id());
            if (account.role() != com.aiscam.antiscam.auth.domain.UserRole.ADMIN
                    || !community.isAdmin(admin, account.username())) {
                throw new ApiException(403, "FORBIDDEN", "需要有效的管理员身份");
            }
        }
        var sanitized = CommunityRedactor.sanitize(reason);
        if (!sanitized.safe() || sanitized.text().length() > 200) {
            throw new ApiException(422, "VALIDATION_FAILED", "作废理由必填且不超过 200 个字符");
        }
        reason = sanitized.text();
        var row = reviews.lock(reviewId).orElseThrow(ApiException::notFound);
        Instant now = clock.now();
        int changed = reviews.invalidateVote(reviewId, voterId, reason, now);
        if (changed == 1) {
            community.insertAudit(admin, "ADMIN", "REVIEW_VOTE_INVALIDATED", "review:" + reviewId,
                    "VALID:" + voterId, "VOID", reason, "review-void-" + reviewId, now);
            if (reviews.decision(reviewId).isPresent()) {
                community.insertAudit(null, "ADMIN", "REVIEW_SNAPSHOT_PRESERVED", "review:" + reviewId,
                        row.status(), row.status(), "结算后的 tally 快照保持不变，如需改变结论必须重新评议",
                        "review-void-" + reviewId, now);
                var updated = reviews.counts(reviewId);
                boolean stillPasses = updated.valid() >= row.minVoters()
                        && (long) updated.forVotes() * 100 >= (long) updated.valid() * row.minPercent();
                if ("PASSED".equals(row.status()) && !stillPasses) {
                    var binding = workflow.suspendApplied(row, now);
                    if (binding != null) openRevalidation(row, binding, now);
                }
            }
        }
        return changed == 1;
    }

    private void openRevalidation(ReviewRepository.ReviewRow row, CommunityWorkflowRepository.Binding binding, Instant now) {
        var admitted = community.admittedByVersion(row.caseVersionId()).orElse(null);
        if (admitted == null) return;
        var context = workflow.context(row.id());
        String candidate = context.candidateText() == null ? binding.baseText() : context.candidateText();
        var draft = new ContributionMergeModel.Draft(row.kind(), row.scope(), row.directionKey(), candidate,
                reviews.evidence(row), reviews.diff(row), "重新确认原评议的决定。"+row.effect(),
                reviews.applicableModes(row), context.assessment());
        int revision = reviews.nextRevision(row.caseVersionId(), row.kind(), row.directionKey());
        Long source = workflow.sourceContributionId(row.proposalId());
        String key = "revalidation:" + row.id();
        long proposal = reviews.insertProposal(row.caseVersionId(), admitted.authorId(), source, draft, revision, "FROZEN", now);
        long review = reviews.insertReview(row.caseVersionId(), proposal, key,
                ContributionMergeApplier.frozenHash(key, revision, draft), draft, revision, row.unsourced(),
                now, now.plusSeconds(windowSeconds()), row.minPercent());
        workflow.freeze(review, draft);
        workflow.bind(review, binding.action(), binding.branchId(), binding.baseRevisionId(), binding.draftBranchId(), binding.baseText());
        workflow.linkRevalidation(review, row.id());
        if (source != null) workflow.linkContributions(proposal, source, workflow.contributionIds(row.proposalId()));
        workflow.notifyCaseMembers(admitted.topicId(), review, "CANDIDATE", now);
    }

    private boolean settle(ReviewRepository.ReviewRow row, Instant now) {
        var counts = reviews.counts(row.id());
        if (counts.valid() < row.minVoters()) return false;
        var binding = workflow.binding(row.id());
        if (!workflow.canSettle(binding)) return false;
        boolean pass = (long) counts.forVotes() * 100 >= (long) counts.valid() * row.minPercent();
        String decision = pass ? "PASS" : "REJECT";
        Long factVersionId = null;
        if (pass && "ADAPTATION".equals(row.kind())) {
            factVersionId = reviews.passedFactVersion(row.caseVersionId()).orElse(null);
        }
        String tally = tallyJson(counts, row);
        if (reviews.insertDecision(row.id(), decision, counts, row.minPercent(), tally, factVersionId, now) == 0) {
            return false;
        }
        reviews.closeReview(row.id(), pass ? "PASSED" : "REJECTED", now);
        reviews.markProposal(row.proposalId(), decision, now);
        if (binding != null) {
            workflow.applyDecision(row, binding, pass, reviews.applicableModes(row), now);
            if (pass && "AMEND".equals(binding.action()) && binding.revalidatesReviewId() == null
                    && "REVIEW_REQUIRED".equals(workflow.binding(row.id()).status())) {
                recheckAmendment(row, binding, now);
            }
        } else if (pass) {
            // Only the newest adopted proposal of the same review object/direction stays "still effective" for
            // ranking; independently adopted directions are left untouched.
            reviews.supersedeAccepted(row.caseVersionId(), row.kind(), row.directionKey(), row.proposalId(), now);
            workflow.publish(row, now);
        }
        community.insertAudit(null, "SYSTEM", "REVIEW_DECIDED", "review:" + row.id(), "OPEN", decision,
                "valid=" + counts.valid() + " for=" + counts.forVotes() + " against=" + counts.againstVotes()
                        + " minPercent=" + row.minPercent() + " factVersion=" + factVersionId,
                "review-" + row.id(), now);
        return true;
    }

    private void recheckAmendment(ReviewRepository.ReviewRow review, CommunityWorkflowRepository.Binding binding, Instant now) {
        var branch = workflow.branch(binding.branchId());
        if (!"ACTIVE".equals(branch.status()) || branch.headRevisionId() == null) return;
        Long originalId = workflow.sourceContributionId(review.proposalId());
        if (originalId == null) return;
        List<String> origins = workflow.contributionIds(review.proposalId());
        var original = community.contribution(originalId).orElse(null);
        var proposal = workflow.proposal(originalId);
        if (original == null || proposal == null) return;
        var data = proposal.data();
        String message = "原票决审核时基础版本已变化，请以当前正文重新核对修改范围和原有依据。"
                + (data.reason() == null ? "" : " 原因：" + data.reason());
        var recheck = new CommunityWorkflowRepository.ProposalData("AMEND", data.title(), data.category(),
                data.selection(), null, message, Long.toString(originalId), data.sourceRevisionId(),
                origins, data.sources(), review.kind());
        long contribution = community.insertContribution(original.topicId(), original.caseVersionId(),
                original.baseVersionId(), original.authorId(), original.body(), original.sourceRefs(), null, now);
        workflow.saveProposal(contribution, binding.branchId(), Long.valueOf(branch.headRevisionId()), null, recheck);
        long job = community.insertJob("COMMUNITY_MERGE", "contribution:" + contribution, "contribution:" + contribution, now);
        community.updateContribution(contribution, "QUEUED", null, job, now);
    }

    private String tallyJson(ReviewRepository.Counts counts, ReviewRepository.ReviewRow row) {
        try {
            return mapper.writeValueAsString(Map.of("validVotes", counts.valid(), "forVotes", counts.forVotes(),
                    "againstVotes", counts.againstVotes(), "minVoters", row.minVoters(),
                    "minPercent", row.minPercent(), "rulesVersion", ReviewRepository.RULES_VERSION,
                    "frozenHash", row.frozenHash()));
        } catch (Exception ex) {
            throw new IllegalStateException("cannot store tally snapshot", ex);
        }
    }

    private CommunityViews.ReviewView view(ReviewRepository.ReviewRow row, long viewerId) {
        var decision = reviews.decision(row.id()).orElse(null);
        int forCount;
        int againstCount;
        if (decision != null) {
            // A settled review always reports the immutable snapshot, even if a vote is later voided.
            forCount = decision.forVotes();
            againstCount = decision.againstVotes();
        } else {
            var counts = reviews.counts(row.id());
            forCount = counts.forVotes();
            againstCount = counts.againstVotes();
        }
        String myVote = reviews.vote(row.id(), viewerId)
                .filter(vote -> vote.invalidatedAt() == null).map(ReviewRepository.VoteRow::position).orElse(null);
        var context = workflow.context(row.id());
        var binding = workflow.binding(row.id());
        return new CommunityViews.ReviewView(Long.toString(row.id()), Long.toString(row.caseVersionId()),
                row.frozenHash(), row.kind(), row.scope(), row.status(), reviews.evidence(row),
                binding != null && "INITIAL".equals(binding.action()) ? List.of() : reviews.diff(row),
                row.effect(), row.openedAt(), row.eligibleAt(), row.minVoters(), row.minPercent(), forCount,
                againstCount, myVote, reviews.applicableModes(row), row.unsourced(),
                binding != null && "INITIAL".equals(binding.action()) && context.candidateText() == null
                        ? binding.baseText() : context.candidateText(),
                binding != null && "INITIAL".equals(binding.action()) ? null : context.assessment(),
                context.publicationStatus(), binding == null ? "AMEND" : binding.action(),
                binding == null ? null : Long.toString(binding.branchId()),
                binding == null ? null : id(binding.baseRevisionId()), binding == null ? null : id(binding.draftBranchId()),
                binding == null ? null : binding.status(), binding == null ? null : id(binding.resultRevisionId()),
                workflow.contributionIds(row.proposalId()), Long.toString(community.admittedByVersion(row.caseVersionId())
                        .orElseThrow(ApiException::notFound).topicId()));
    }

    private static String id(Long value) { return value == null ? null : value.toString(); }

    private String parseFrozenHash(JsonNode body) {
        if (body == null || !body.isObject() || !body.hasNonNull("frozenHash")) {
            throw CommunityService.invalidBody();
        }
        String hash = body.get("frozenHash").asText();
        if (!hash.matches("[0-9a-f]{64}")) {
            throw new ApiException(422, "VALIDATION_FAILED", "评议对象哈希无效");
        }
        return hash;
    }

    private VoteInput parseVote(JsonNode body) {
        if (body == null || !body.isObject()) throw CommunityService.invalidBody();
        try {
            VoteInput input = mapper.treeToValue(body, VoteInput.class);
            if (input == null || input.frozenHash() == null || !input.frozenHash().matches("[0-9a-f]{64}")
                    || !List.of("FOR", "AGAINST").contains(input.position())) {
                throw new ApiException(422, "VALIDATION_FAILED", "投票对象哈希或立场无效");
            }
            return input;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw CommunityService.invalidBody();
        }
    }

    static long windowSeconds() {
        return WINDOW_HOURS * 60 * 60;
    }
}
