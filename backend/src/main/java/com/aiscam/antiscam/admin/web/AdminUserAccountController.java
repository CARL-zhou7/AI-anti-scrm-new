package com.aiscam.antiscam.admin.web;

import com.aiscam.antiscam.admin.service.AdminUserAccountService;
import com.aiscam.antiscam.auth.service.LoginSessions;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.content.page.PageQuery;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/anti.scam/v1/admin/users/{id}")
public class AdminUserAccountController {
    private final AdminUserAccountService accounts;
    private final LoginSessions sessions;

    public AdminUserAccountController(AdminUserAccountService accounts, LoginSessions sessions) {
        this.accounts = accounts;
        this.sessions = sessions;
    }

    public record PasswordChange(String password, String confirmPassword) {}

    @PutMapping("/password")
    public ApiResponse<Void> reset(@AuthenticationPrincipal Account admin, @PathVariable String id,
            @RequestBody PasswordChange body) {
        var before = accounts.resetPassword(Long.parseLong(admin.id()), PageQuery.id(id), body.password(), body.confirmPassword());
        sessions.revokeUser(before);
        return ApiResponse.ok(null);
    }

    @DeleteMapping
    public ApiResponse<Void> remove(@AuthenticationPrincipal Account admin, @PathVariable String id) {
        var before = accounts.removeAccess(Long.parseLong(admin.id()), PageQuery.id(id));
        if (before != null) sessions.revokeUser(before);
        return ApiResponse.ok(null);
    }
}
