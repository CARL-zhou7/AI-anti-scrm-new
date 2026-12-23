package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin community views share the exact weighted rule with the community ranking (45% independent valid voters,
 * 25% visible comments, 30% adopted still-effective supplements/corrections; likes display only). The admin also
 * sees contributions whose AI merge is pending and can requeue them.
 */
@RestController
@RequestMapping("/anti.scam/v1/admin/community")
public class AdminCommunityController {
    private final RankingService ranking;
    private final AdminCommunityService adminCommunity;
    private final ReviewService reviews;

    public AdminCommunityController(RankingService ranking, AdminCommunityService adminCommunity, ReviewService reviews) {
        this.ranking = ranking;
        this.adminCommunity = adminCommunity;
        this.reviews = reviews;
    }

    @GetMapping("/ranking")
    public ApiResponse<CommunityViews.RankPage> ranking(@AuthenticationPrincipal Account account,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String asOf,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(ranking.adminRanking(account, category, search, asOf, limit));
    }

    @GetMapping("/contributions/pending")
    public ApiResponse<List<CommunityViews.PendingContributionView>> pending(
            @RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) {
            throw new com.aiscam.antiscam.common.error.ApiException(400, "INVALID_REQUEST",
                    "分页大小必须在 1 到 100 之间");
        }
        return ApiResponse.ok(adminCommunity.pendingContributions(limit));
    }

    @GetMapping("/records")
    public ApiResponse<List<CommunityViews.AdminEntry>> records(@RequestParam String section,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(adminCommunity.records(section, search, limit));
    }

    @GetMapping("/case-types")
    public ApiResponse<List<String>> caseTypes() {
        return ApiResponse.ok(adminCommunity.caseTypes());
    }

    @PostMapping("/contributions/{id}/retry")
    public ApiResponse<AdminCommunityService.ContributionRetry> retry(@PathVariable String id) {
        long contributionId = CommunityService.parseId(id);
        return ApiResponse.ok(adminCommunity.retry(contributionId));
    }

    public record ModerationDecision(String decision, String reason) {}
    public record VoteInvalidation(String reason) {}

    @PostMapping("/reviews/{id}/votes/{voterId}/invalidate")
    public ApiResponse<Void> invalidate(@AuthenticationPrincipal Account account, @PathVariable String id,
            @PathVariable String voterId, @org.springframework.web.bind.annotation.RequestBody VoteInvalidation body) {
        if (account == null || body == null) throw CommunityService.invalidBody();
        if (!reviews.invalidateVote(account, CommunityService.parseId(id), CommunityService.parseId(voterId), body.reason())) {
            throw com.aiscam.antiscam.common.error.ApiException.notFound();
        }
        return ApiResponse.ok(null);
    }

    @PostMapping("/contributions/{id}/moderation")
    public ApiResponse<Void> moderation(@AuthenticationPrincipal Account account, @PathVariable String id,
            @org.springframework.web.bind.annotation.RequestBody ModerationDecision body) {
        if (body == null) throw CommunityService.invalidBody();
        adminCommunity.reviewModeration(account, CommunityService.parseId(id), body.decision(), body.reason());
        return ApiResponse.ok(null);
    }
}
