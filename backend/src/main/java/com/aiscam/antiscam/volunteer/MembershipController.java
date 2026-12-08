package com.aiscam.antiscam.volunteer;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.common.web.RequestIds;
import com.aiscam.antiscam.volunteer.MembershipService.*;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/anti.scam/v1")
public class MembershipController {
    private final MembershipService service;

    public MembershipController(MembershipService service) { this.service = service; }

    @GetMapping("/me/membership")
    public ApiResponse<Membership> mine(@AuthenticationPrincipal Account account) {
        return ApiResponse.ok(service.current(Long.parseLong(account.id())));
    }

    @GetMapping("/admin/users")
    public ApiResponse<UserPage> list(@AuthenticationPrincipal Account admin,
            @RequestParam(required = false) String query, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.list(admin.id(), query, cursor, limit));
    }

    @PutMapping("/admin/users/{id}/volunteer")
    public ApiResponse<Membership> change(@AuthenticationPrincipal Account admin, @PathVariable String id,
            @RequestBody Change body) {
        if (!id.matches("[1-9][0-9]{0,19}")) throw new ApiException(400, "INVALID_REQUEST", "用户编号格式错误");
        long userId;
        try { userId = Long.parseLong(id); }
        catch (NumberFormatException ex) { throw ApiException.notFound(); }
        return ApiResponse.ok(service.change(Long.parseLong(admin.id()), userId, body, RequestIds.current()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> invalidRequest(Exception ex) {
        if (ex.getCause() instanceof MismatchedInputException) {
            return ResponseEntity.status(422).body(ApiResponse.error("VALIDATION_FAILED", "字段类型或取值不正确", null));
        }
        return ResponseEntity.badRequest().body(ApiResponse.error("INVALID_REQUEST", "请求格式错误", null));
    }
}
