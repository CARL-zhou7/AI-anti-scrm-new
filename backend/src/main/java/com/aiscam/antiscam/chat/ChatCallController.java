package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatCallModels.*;
import static com.aiscam.antiscam.chat.ChatService.id;

import com.aiscam.antiscam.auth.service.LoginSessions;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/anti.scam/v1/chat/calls")
class ChatCallController {
    private final ChatCalls calls;
    ChatCallController(ChatCalls calls) { this.calls = calls; }

    @GetMapping("/disclosure")
    ApiResponse<Disclosure> disclosure(@AuthenticationPrincipal Account account) {
        return ApiResponse.ok(calls.disclosure(id(account.id())));
    }

    @PutMapping("/disclosure")
    ApiResponse<Disclosure> disclosure(@AuthenticationPrincipal Account account, @Valid @RequestBody DisclosureWrite body) {
        return ApiResponse.ok(calls.updateDisclosure(id(account.id()), body));
    }

    @GetMapping
    ApiResponse<ChatModels.Page<Call>> list(@AuthenticationPrincipal Account account,
            @RequestParam(required = false) String dialogId, @RequestParam(defaultValue = "false") boolean activeOnly,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(calls.list(id(account.id()), dialogId, activeOnly, cursor, limit));
    }

    @PostMapping
    ApiResponse<Call> dial(@AuthenticationPrincipal Account account, @Valid @RequestBody Dial body, HttpServletRequest http) {
        return ApiResponse.ok(calls.dial(id(account.id()), boundSession(http), body));
    }

    @GetMapping("/{callId}")
    ApiResponse<Call> get(@AuthenticationPrincipal Account account, @PathVariable String callId) {
        return ApiResponse.ok(calls.get(id(account.id()), id(callId)));
    }

    @DeleteMapping("/{callId}")
    ApiResponse<ChatModels.Done> hide(@AuthenticationPrincipal Account account, @PathVariable String callId) {
        return ApiResponse.ok(calls.hide(id(account.id()), id(callId)));
    }

    @PostMapping("/{callId}/actions")
    ApiResponse<Call> action(@AuthenticationPrincipal Account account, @PathVariable String callId,
            @Valid @RequestBody Change body, HttpServletRequest http) {
        return ApiResponse.ok(calls.action(id(account.id()), boundSession(http), id(callId), body));
    }

    @PostMapping("/{callId}/credentials")
    ApiResponse<Credential> credentials(@AuthenticationPrincipal Account account, @PathVariable String callId,
            @Valid @RequestBody Device body, HttpServletRequest http) {
        return ApiResponse.ok(calls.credentials(id(account.id()), boundSession(http), id(callId), body));
    }

    @PutMapping("/{callId}/media-readiness")
    ApiResponse<Call> readiness(@AuthenticationPrincipal Account account, @PathVariable String callId,
            @Valid @RequestBody MediaReadiness body, HttpServletRequest http) {
        return ApiResponse.ok(calls.readiness(id(account.id()), boundSession(http), id(callId), body));
    }

    private static byte[] boundSession(HttpServletRequest http) {
        var session = http.getSession(false);
        return session == null ? null : LoginSessions.sessionDigest(session.getId());
    }
}
