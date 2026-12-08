package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/anti.scam/v1/admin")
public class AdminCaseController {
    private final AdminCaseService service;

    public AdminCaseController(AdminCaseService service) { this.service = service; }

    @GetMapping("/cases/{id}")
    public ApiResponse<AdminCaseService.AdminCase> detail(@AuthenticationPrincipal Account account,
            @PathVariable String id, @RequestParam(required = false) String versionId) {
        return ApiResponse.ok(service.detail(account, id, versionId));
    }
}
