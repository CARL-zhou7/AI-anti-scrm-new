package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.content.page.PageQuery;
import com.aiscam.antiscam.history.service.PersonalActivityService;
import com.aiscam.antiscam.volunteer.submission.SubmissionService.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/anti.scam/v1")
public class SubmissionController {
    private final SubmissionService service;
    private final PersonalActivityService history;

    public SubmissionController(SubmissionService service, PersonalActivityService history) {
        this.service = service;
        this.history = history;
    }

    @PostMapping({"/cases", "/cases/{id}/versions"})
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CaseWrite> submit(@AuthenticationPrincipal Account account,
            @PathVariable(required = false) String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.submit(account, id, body));
    }

    @GetMapping("/cases/{id}")
    public ApiResponse<Detail> detail(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestParam(required = false) String versionId) {
        return ApiResponse.ok(service.detail(account, id, versionId));
    }

    @GetMapping("/me/activity")
    public ApiResponse<?> list(@AuthenticationPrincipal Account account,
            @RequestParam(required = false) String kind, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit, @RequestParam MultiValueMap<String, String> query) {
        for (var supported : PersonalActivityService.Kind.values()) {
            if (supported.name().equals(kind)) {
                PageQuery.validate(query, Set.of("kind", "cursor", "limit"));
                return ApiResponse.ok(history.list(Long.parseLong(account.id()), supported, cursor, PageQuery.limit(query)));
            }
        }
        return ApiResponse.ok(service.list(account, kind, cursor, limit));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> malformed() {
        var error = SubmissionService.invalidRequest();
        return ResponseEntity.badRequest().body(ApiResponse.error(error.code, error.getMessage(), null));
    }
}
