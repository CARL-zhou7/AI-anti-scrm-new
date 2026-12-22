package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatAnalysisModels.*;
import static com.aiscam.antiscam.chat.ChatService.id;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/anti.scam/v1")
class ChatAnalysisController {
    private final ChatTranscripts transcripts;
    private final ChatAnalysis analysis;
    private final ChatReports reports;
    private final ChatProcessingConfig config;

    ChatAnalysisController(ChatTranscripts transcripts, ChatAnalysis analysis, ChatReports reports, ChatProcessingConfig config) {
        this.transcripts = transcripts; this.analysis = analysis; this.reports = reports; this.config = config;
    }

    @GetMapping("/chat/processing")
    ApiResponse<ChatProcessingConfig.Capabilities> capabilities() {
        return ApiResponse.ok(config.capabilities());
    }

    @PostMapping("/chat/transcripts")
    ApiResponse<Transcript> transcribe(@AuthenticationPrincipal Account account, @Valid @RequestBody TranscriptRequest body) {
        return ApiResponse.ok(transcripts.request(id(account.id()), body));
    }

    @GetMapping("/chat/transcripts/{transcriptId}")
    ApiResponse<Transcript> transcript(@AuthenticationPrincipal Account account, @PathVariable String transcriptId) {
        return ApiResponse.ok(transcripts.get(id(account.id()), id(transcriptId)));
    }

    @PostMapping("/conversation-analyses/preview")
    ApiResponse<Preview> preview(@AuthenticationPrincipal Account account, @Valid @RequestBody Selection body) {
        return ApiResponse.ok(analysis.preview(id(account.id()), body));
    }

    @PostMapping("/conversation-analyses")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ApiResponse<Analysis> create(@AuthenticationPrincipal Account account, @Valid @RequestBody Selection body) {
        return ApiResponse.ok(analysis.create(id(account.id()), body));
    }

    @GetMapping("/conversation-analyses/{analysisId}")
    ApiResponse<Analysis> get(@AuthenticationPrincipal Account account, @PathVariable String analysisId) {
        return ApiResponse.ok(analysis.get(id(account.id()), id(analysisId)));
    }

    @PostMapping("/conversation-analyses/{analysisId}/actions")
    ApiResponse<Analysis> action(@AuthenticationPrincipal Account account, @PathVariable String analysisId,
                                 @Valid @RequestBody AnalysisAction body) {
        return ApiResponse.ok(analysis.action(id(account.id()), id(analysisId), body));
    }

    @GetMapping("/chat/notices")
    ApiResponse<NoticePage> notices(@AuthenticationPrincipal Account account, @RequestParam(defaultValue = "20") int limit,
                                   @RequestParam(required = false) String cursor) {
        return ApiResponse.ok(reports.notices(id(account.id()), limit, cursor));
    }

    @PutMapping("/chat/notices/{noticeId}/read")
    ApiResponse<ChatModels.Done> read(@AuthenticationPrincipal Account account, @PathVariable String noticeId) {
        return ApiResponse.ok(reports.read(id(account.id()), id(noticeId)));
    }

    @GetMapping("/chat/reports/{reportId}")
    ApiResponse<Report> report(@AuthenticationPrincipal Account account, @PathVariable String reportId) {
        return ApiResponse.ok(reports.report(id(account.id()), id(reportId)));
    }
}
