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

    @Transactional(readOnly = true)
    public List<CommunityRepository.ContributionRow> pendingContributions(int limit) {
        return community.pendingContributions(limit);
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
}
