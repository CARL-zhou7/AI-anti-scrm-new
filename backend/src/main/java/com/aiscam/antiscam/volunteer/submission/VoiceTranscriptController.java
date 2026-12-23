package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.volunteer.submission.VoiceTranscriptService.TranscriptView;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartHttpServletRequest;

@RestController
@RequestMapping({"/anti.scam/v1/voice-transcripts", "/anti.scam/v1/admin/voice-transcripts"})
public class VoiceTranscriptController {
    private final VoiceTranscriptService service;

    public VoiceTranscriptController(VoiceTranscriptService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<TranscriptView> upload(@AuthenticationPrincipal Account account, MultipartHttpServletRequest request) {
        return ApiResponse.ok(service.upload(account, request));
    }

    @GetMapping("/{id}")
    public ApiResponse<TranscriptView> get(@AuthenticationPrincipal Account account, @PathVariable String id) {
        return ApiResponse.ok(service.get(account, id));
    }
}
