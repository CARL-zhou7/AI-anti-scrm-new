package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatService.id;

import com.aiscam.antiscam.auth.service.LoginSessions;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/anti.scam/v1/chat")
class ChatRecordingController {
    private final ChatRecordings recordings;
    private final ChatAnalysis analysis;
    ChatRecordingController(ChatRecordings recordings, ChatAnalysis analysis) { this.recordings = recordings; this.analysis = analysis; }

    @GetMapping("/calls/{callId}/analysis")
    ApiResponse<ChatAnalysisModels.Analysis> analysis(@AuthenticationPrincipal Account account, @PathVariable String callId) {
        return ApiResponse.ok(analysis.recentCall(id(account.id()), id(callId)));
    }

    @PutMapping("/calls/{callId}/recording-consent")
    ApiResponse<ChatCallModels.Call> choose(@AuthenticationPrincipal Account account, @PathVariable String callId,
            @Valid @RequestBody ChatCallModels.RecordingChoice body, HttpServletRequest http) {
        var session = http.getSession(false);
        return ApiResponse.ok(recordings.choose(id(account.id()),
                session == null ? null : LoginSessions.sessionDigest(session.getId()), id(callId), body));
    }

    @GetMapping("/calls/{callId}/recording")
    ApiResponse<ChatCallModels.Recording> get(@AuthenticationPrincipal Account account, @PathVariable String callId) {
        return ApiResponse.ok(recordings.get(id(account.id()), id(callId)));
    }

    @GetMapping("/calls/{callId}/recording/slices/{sliceId}/audio")
    ResponseEntity<Resource> audio(@AuthenticationPrincipal Account account, @PathVariable String callId, @PathVariable String sliceId,
                                   @RequestParam(defaultValue = "false") boolean mixed) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).contentType(MediaType.parseMediaType("audio/wav"))
                .body(new ByteArrayResource(recordings.audio(id(account.id()), id(callId), id(sliceId), mixed)));
    }

    @GetMapping("/rtc/recording-callback")
    ResponseEntity<Void> callbackProbe() { return ResponseEntity.ok().build(); }

    @PostMapping("/rtc/recording-callback")
    ResponseEntity<Void> callback(@RequestBody JsonNode body) {
        recordings.callback(body);
        return ResponseEntity.ok().build();
    }
}
