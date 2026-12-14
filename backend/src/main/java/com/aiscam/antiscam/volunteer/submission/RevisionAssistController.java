package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Guided revision endpoints for the web editor. They never persist a draft or submit a revision. */
@RestController
@RequestMapping("/anti.scam/v1")
public class RevisionAssistController {
    private final RevisionAssistService service;

    public RevisionAssistController(RevisionAssistService service) {
        this.service = service;
    }

    @PostMapping("/cases/{id}/revision-assist")
    public ApiResponse<RevisionAssistService.Start> start(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.start(account, id, body));
    }

    @PostMapping("/cases/{id}/revision-assist/suggest")
    public ApiResponse<RevisionAssistService.Suggestion> suggest(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.ok(service.suggest(account, id, body));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> malformed() {
        var error = SubmissionService.invalidRequest();
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(error.code, error.getMessage(), null));
    }
}
