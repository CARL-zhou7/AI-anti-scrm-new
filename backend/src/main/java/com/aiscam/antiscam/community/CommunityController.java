package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Community feed, frozen detail, comments, likes and contributions. */
@RestController
@RequestMapping("/anti.scam/v1")
public class CommunityController {
    private final CommunityService service;
    private final RankingService ranking;

    public CommunityController(CommunityService service, RankingService ranking) {
        this.service = service;
        this.ranking = ranking;
    }

    @GetMapping("/community/cases")
    public ApiResponse<CommunityViews.CasePage> list(@AuthenticationPrincipal Account account,
            @RequestParam(required = false) String category, @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "ALL") String filter,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.list(account, category, search, filter, cursor, limit));
    }

    /** Weighted rolling-7-day ranking (only adopted cases; likes are display-only). */
    @GetMapping("/community/ranking")
    public ApiResponse<CommunityViews.RankPage> ranking(@AuthenticationPrincipal Account account,
            @RequestParam(required = false) String category, @RequestParam(required = false) String asOf,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(ranking.ranking(account, category, asOf, cursor, limit));
    }

    /** Web detail for the community page; the contract CASE_READER detail is served by GET /cases/{id}. */
    @GetMapping("/community/cases/{id}")
    public ApiResponse<CommunityViews.CaseDetailView> detail(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String versionId,
            @RequestParam(required = false) String branchId) {
        return ApiResponse.ok(service.detail(account, id, versionId, branchId));
    }

    @GetMapping("/cases/{id}/comments")
    public ApiResponse<CommunityViews.CommentPage> comments(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.comments(account, id, cursor, limit));
    }

    @PostMapping("/cases/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CommunityViews.CommentView> addComment(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.addComment(account, id, body));
    }

    @PutMapping("/cases/{id}/like")
    public ApiResponse<CommunityViews.LikeView> like(@AuthenticationPrincipal Account account,
            @PathVariable String id) {
        return ApiResponse.ok(service.like(account, id, true));
    }

    @DeleteMapping("/cases/{id}/like")
    public ApiResponse<CommunityViews.LikeView> unlike(@AuthenticationPrincipal Account account,
            @PathVariable String id) {
        return ApiResponse.ok(service.like(account, id, false));
    }

    @GetMapping("/cases/{id}/contributions")
    public ApiResponse<CommunityViews.ContributionPage> contributions(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.contributions(account, id, cursor, limit));
    }

    @PostMapping("/cases/{id}/contributions")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<CommunityViews.ContributionView> contribute(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.contribute(account, id, body));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> malformed() {
        var error = CommunityService.invalidBody();
        return ResponseEntity.badRequest().body(ApiResponse.error(error.code, error.getMessage(), null));
    }
}
