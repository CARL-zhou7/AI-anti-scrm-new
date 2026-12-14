package com.aiscam.antiscam.community;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Frozen reviews: read one object or the case list, vote once per object and person. */
@RestController
@RequestMapping("/anti.scam/v1")
public class ReviewController {
    private final ReviewService service;

    public ReviewController(ReviewService service) {
        this.service = service;
    }

    @GetMapping("/cases/{id}/reviews")
    public ApiResponse<CommunityViews.ReviewPage> list(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String versionId,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.list(account, id, versionId, cursor, limit));
    }

    @GetMapping("/reviews/{id}")
    public ApiResponse<CommunityViews.ReviewView> get(@AuthenticationPrincipal Account account,
            @PathVariable String id) {
        return ApiResponse.ok(service.get(account, id));
    }

    @PutMapping("/reviews/{id}/vote")
    public ApiResponse<CommunityViews.ReviewView> vote(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.vote(account, id, body));
    }

    @DeleteMapping("/reviews/{id}/vote")
    public ApiResponse<CommunityViews.ReviewView> withdrawVote(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.withdrawVote(account, id, body));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> malformed() {
        var error = CommunityService.invalidBody();
        return ResponseEntity.badRequest().body(ApiResponse.error(error.code, error.getMessage(), null));
    }
}
