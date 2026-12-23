package com.aiscam.antiscam.community;

import com.aiscam.antiscam.common.error.ApiException;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Admin support actions that do not change any decision: retry a pending AI merge and list its queue. */
@Service
public class AdminCommunityService {
    private final CommunityRepository community;
    private final CommunityConfig.ReviewClock clock;

    public AdminCommunityService(CommunityRepository community, CommunityConfig.ReviewClock clock) {
        this.community = community;
        this.clock = clock;
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<CommunityViews.AdminEntry> records(String section, String search, int limit) {
        if (!java.util.Set.of("cases", "proposals", "reviews", "branches").contains(section) || limit < 1 || limit > 100) {
            throw new ApiException(400, "INVALID_REQUEST", "请选择有效的管理分区和分页大小");
        }
        return community.adminRecords(section, CommunityService.searchTerm(search), limit);
    }

    @Transactional(readOnly = true)
    public List<String> caseTypes() {
        return community.visibleCaseTypes();
    }

    @Transactional(readOnly = true)
    public List<CommunityViews.PendingContributionView> pendingContributions(int limit) {
        return community.pendingContributions(limit).stream().map(item -> {
            var row = item.contribution();
            var sources = item.sources().stream().filter(source -> row.sourceRefs().contains(source.id()))
                    .map(source -> new CommunityViews.Source(source.id(), source.type(),
                            CommunityRedactor.display(source.quote()), null)).toList();
            boolean retryable = row.jobId() != null && "FAILED".equals(item.jobStatus())
                    && !"INPUT_UNSAFE_PENDING".equals(row.errorCode());
            return new CommunityViews.PendingContributionView(Long.toString(row.id()), Long.toString(row.topicId()),
                    Long.toString(row.baseVersionId()), Long.toString(row.authorId()), item.authorName(),
                    item.category(), item.caseTitle(),
                    item.caseText() == null ? null : CommunityRedactor.display(item.caseText()),
                    CommunityRedactor.display(row.body()), sources,
                    row.sourceCommentId() == null ? null : Long.toString(row.sourceCommentId()),
                    row.status(), row.errorCode(), retryable, row.createdAt(), row.updatedAt(), community.processingNote(row.id()));
        }).toList();
    }

    /**
     * Requeues a contribution whose model call failed. The volunteer text was never converted into material, so
     * retrying is safe and cannot duplicate proposals: the job is exclusive and proposals are created only on success.
     */
    @Transactional
    public ContributionRetry retry(long contributionId) {
        var row = community.contribution(contributionId).orElseThrow(ApiException::notFound);
        if ("SUCCEEDED".equals(row.status())) {
            throw new ApiException(409, "STATE_CONFLICT", "该补充已成功归并，无需重试");
        }
        if (row.jobId() == null) {
            throw new ApiException(409, "STATE_CONFLICT", "该补充没有可重试的任务");
        }
        Instant now = clock.now();
        if (!community.reopenJob(row.jobId(), now)) {
            throw new ApiException(409, "STATE_CONFLICT", "归并任务不在待重试状态");
        }
        community.updateContribution(contributionId, "QUEUED", null, null, now);
        community.insertAudit(null, "ADMIN", "CONTRIBUTION_MERGE_RETRIED",
                "community_contribution:" + contributionId, "PENDING", "QUEUED",
                "admin requeued the pending AI merge", "admin-merge-retry-" + contributionId, now);
        return new ContributionRetry(Long.toString(contributionId), row.jobId().toString(), "QUEUED");
    }

    public record ContributionRetry(String contributionId, String jobId, String status) {}

    @Transactional
    public void reviewModeration(com.aiscam.antiscam.auth.web.dto.Account account, long contributionId,
                                 String decision, String reason) {
        if (account == null || account.role() != com.aiscam.antiscam.auth.domain.UserRole.ADMIN
                || !community.isAdmin(CommunityService.parseId(account.id()),account.username())) {
            throw new ApiException(403,"FORBIDDEN","需要有效的管理员身份");
        }
        var safe = CommunityRedactor.sanitize(reason);
        if (!java.util.Set.of("APPROVE","REJECT").contains(decision == null ? "" : decision)
                || !safe.safe() || safe.text().length() > 2000) throw new ApiException(422,"VALIDATION_FAILED","请填写决定及不超过2000字的脱敏复核说明");
        community.lockContribution(contributionId);
        var row = community.contribution(contributionId).orElseThrow(ApiException::notFound);
        if (!"CONTENT_REVIEW_REQUIRED".equals(row.errorCode()) || !"FAILED".equals(row.status())) {
            throw new ApiException(409,"STATE_CONFLICT","该建议当前不在待人工复核状态");
        }
        Instant now = clock.now();
        long actor = CommunityService.parseId(account.id());
        if ("APPROVE".equals(decision)) {
            if (row.jobId() == null || !community.releaseModeration(contributionId,row.jobId(),actor,safe.text(),now)) {
                throw new ApiException(409,"STATE_CONFLICT","当前任务不能重新提交");
            }
        } else community.rejectModeration(contributionId,safe.text(),now);
        community.insertAudit(actor,"ADMIN","CONTRIBUTION_MODERATION_"+decision,"community_contribution:"+contributionId,
                "HOLD",decision,safe.text(),"moderation-"+contributionId,now);
    }
}
