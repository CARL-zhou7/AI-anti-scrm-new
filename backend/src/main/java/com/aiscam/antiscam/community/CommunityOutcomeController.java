package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/anti.scam/v1")
public class CommunityOutcomeController {
    private final CommunityOutcomeService outcomes;

    public CommunityOutcomeController(CommunityOutcomeService outcomes) {
        this.outcomes = outcomes;
    }

    public record CaseTitle(String versionId, String title) {}
    public record OutcomeTitle(String frozenHash, String title) {}

    @GetMapping("/community/outcome-groups")
    public ApiResponse<List<CommunityOutcomeService.OutcomeGroup>> groups(@AuthenticationPrincipal Account account) {
        return ApiResponse.ok(outcomes.groups(account));
    }

    @PutMapping("/admin/community/cases/{topicId}/approved-title")
    public ApiResponse<Void> approveTitle(@AuthenticationPrincipal Account account, @PathVariable String topicId,
                                         @RequestBody CaseTitle body) {
        outcomes.approveTitle(account, topicId, body.versionId(), body.title());
        return ApiResponse.ok(null);
    }

    @PutMapping("/admin/community/cases/{topicId}/outcomes/{reviewId}")
    public ApiResponse<Void> retain(@AuthenticationPrincipal Account account, @PathVariable String topicId,
                                    @PathVariable String reviewId, @RequestBody OutcomeTitle body) {
        outcomes.retain(account, topicId, reviewId, body.frozenHash(), body.title());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/admin/community/cases/{topicId}/outcomes/{reviewId}")
    public ApiResponse<Void> withdraw(@AuthenticationPrincipal Account account, @PathVariable String topicId,
                                      @PathVariable String reviewId) {
        outcomes.withdraw(account, topicId, reviewId);
        return ApiResponse.ok(null);
    }
}
