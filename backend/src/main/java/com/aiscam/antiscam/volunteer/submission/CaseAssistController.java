package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/anti.scam/v1")
public class CaseAssistController {
    private final CaseAssistService service;

    public CaseAssistController(CaseAssistService service) {
        this.service = service;
    }

    /** Draft-only helper for the web editor; it never creates a case or queues a review job. */
    @PostMapping("/cases/assist")
    public ApiResponse<CaseAssistService.Draft> assist(@AuthenticationPrincipal Account account,
            @RequestBody JsonNode body) {
        return ApiResponse.ok(service.analyze(account, body));
    }
}
