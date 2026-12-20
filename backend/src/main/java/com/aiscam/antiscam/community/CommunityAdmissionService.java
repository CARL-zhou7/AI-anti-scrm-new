package com.aiscam.antiscam.community;

import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admission of the current effective revision into the community.
 *
 * <p>Runs independently of the module-1 check completion path, so pre-existing eligible drafts and late check
 * results are admitted by the same policy: content PASS, at least three completeness stars, and a redaction
 * projection the policy is sure about. Sources are optional; an unsourced revision keeps the unsourced marker and
 * still can be discussed and reviewed (without being labelled as a verified fact). Admission is idempotent by the
 * unique topic row, opens only the fact review object, and blocked revisions leave a single audited reason instead
 * of a public row.</p>
 */
@Service
public class CommunityAdmissionService {
    private final CommunityRepository community;
    private final ReviewRepository reviews;
    private final CommunityConfig.ReviewClock clock;
    private final CommunityWorkflowRepository workflow;

    public CommunityAdmissionService(CommunityRepository community, ReviewRepository reviews,
                                     CommunityConfig.ReviewClock clock, CommunityWorkflowRepository workflow) {
        this.community = community;
        this.reviews = reviews;
        this.clock = clock;
        this.workflow = workflow;
    }

    @Transactional
    public boolean tryAdmit(long topicId, long versionId) {
        community.lockTopic(topicId);
        var topic = community.topic(topicId).orElse(null);
        if (topic == null || topic.currentDraftId() == null || topic.currentDraftId() != versionId) {
            return false;
        }
        if (community.admittedVersion(topicId).isPresent()) {
            return false;
        }
        var checks = community.latestChecks(versionId).orElse(null);
        if (checks == null || !checks.admissible()) {
            return false;
        }
        Instant now = clock.now();
        var projection = CommunityRedactor.project(community.privateText(versionId), community.evidence(versionId)
                .stream().map(item -> new CommunityRedactor.RawSource(item.id(), item.type(), item.quote(),
                        item.locator())).toList());
        if (!projection.safe()) {
            if (!community.auditExists("COMMUNITY_ADMISSION_BLOCKED", "case_version:" + versionId)) {
                community.insertAudit(null, "SYSTEM", "COMMUNITY_ADMISSION_BLOCKED", "case_version:" + versionId,
                        "PRIVATE", "PRIVATE", projection.reason() + "/" + CommunityRedactor.POLICY,
                        "admission-" + versionId, now);
            }
            return false;
        }
        boolean unsourced = projection.sources().isEmpty();
        int inserted = community.insertAdmittedCase(topicId, versionId, topic.authorId(), topic.category(),
                projection.text(), checks.stars(), unsourced, projection.sources().stream()
                        .map(source -> new CommunityViews.Source(source.id(), source.type(), source.quote(),
                                source.url()))
                        .toList(), now);
        if (inserted == 0) {
            return false;
        }
        community.insertAudit(null, "SYSTEM", "COMMUNITY_ADMITTED", "case_version:" + versionId, "PRIVATE",
                "COMMUNITY", "stars=" + checks.stars() + (unsourced ? " unsourced" : "")
                        + " policy=" + CommunityRedactor.POLICY, "admission-" + versionId, now);
        var publicSources = projection.sources().stream()
                .map(source -> new CommunityViews.Source(source.id(), source.type(), source.quote(), source.url()))
                .toList();
        long reviewId = reviews.insertAdmissionFactReview(versionId, topic.authorId(), projection.text(),
                publicSources, unsourced, now);
        long branch = workflow.createBranch(topicId, null, "主分支", "初始案例确认", topic.authorId(), now);
        workflow.bind(reviewId, "INITIAL", branch, null, null, projection.text());
        workflow.notifyMembers(topicId, reviewId, "CANDIDATE", now);
        community.insertAudit(null, "SYSTEM", "REVIEW_OPENED", "review:" + reviewId, "FROZEN", "OPEN",
                "admission frozen FACT object; eligible at +24h, 3 voters, 80%", "admission-" + versionId, now);
        return true;
    }

    /**
     * A later revision can be fully eligible while the already frozen version must not be silently replaced.
     * Record the deferral once so the undecided publication policy is visible instead of guessed.
     */
    @Transactional
    public boolean noteRevisionDeferred(long topicId, long versionId) {
        community.lockTopic(topicId);
        var topic = community.topic(topicId).orElse(null);
        if (topic == null || topic.currentDraftId() == null || topic.currentDraftId() != versionId) {
            return false;
        }
        if (community.admittedVersion(topicId).isEmpty()) {
            return false;
        }
        String objectRef = "case_version:" + versionId;
        if (community.auditExists("COMMUNITY_REVISION_DEFERRED", objectRef)) {
            return false;
        }
        community.insertAudit(null, "SYSTEM", "COMMUNITY_REVISION_DEFERRED", objectRef, "COMMUNITY", "COMMUNITY",
                "新修订已达到准入条件，但冻结版本替换策略尚未确认，未自动替换已公开版本",
                "admission-deferred-" + versionId, clock.now());
        return true;
    }
}
