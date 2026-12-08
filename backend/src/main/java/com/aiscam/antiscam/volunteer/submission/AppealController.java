package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.volunteer.submission.AppealService.Issue;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/anti.scam/v1")
public class AppealController {
    private final AppealService service;

    public AppealController(AppealService service) {
        this.service = service;
    }

    @PostMapping("/cases/{id}/appeals")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Issue> appeal(@AuthenticationPrincipal Account account, @PathVariable String id,
            @RequestBody JsonNode body) {
        return ApiResponse.ok(service.submit(account, id, body));
    }
}
