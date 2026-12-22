package com.aiscam.antiscam.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

final class ChatAnalysisModels {
    private ChatAnalysisModels() {}
    enum Source { MESSAGES, VOICE, CALL }
    enum Action { RETRY_MISSING, CONTINUE_PARTIAL, CANCEL }
    record Selection(@NotNull Source sourceType, String dialogId, List<@NotBlank String> messageIds,
                     OffsetDateTime fromAt, OffsetDateTime toAt, String callId, String requestKey) {}
    record Preview(int eligibleMessages, int needsTranscription, int excludedCalls) {}
    record TranscriptRequest(@NotNull Source sourceType, @NotBlank String sourceId, @NotBlank String requestKey,
                             boolean retryMissing) {}
    record AnalysisAction(@NotBlank String requestKey, @NotBlank String expectedVersion, @NotNull Action action) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Gap(String reason, boolean retryable, String messageId, String speakerId, Integer startMs, Integer endMs) {}
    record Utterance(String utteranceId, String speakerId, int startMs, int endMs, String text, String quality) {}
    record Transcript(String transcriptId, Source sourceType, String sourceId, String generation, String status,
                      List<Utterance> utterances, List<Gap> gaps) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Analysis(String analysisId, Source sourceType, String status, String version, boolean partial,
                    List<Gap> gaps, String errorCode, Instant createdAt) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Notice(String noticeId, Instant createdAt, Instant expiresAt, boolean read, String summary,
                  String kind, String reportId) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record NoticePage(List<Notice> items, boolean hasMore, String nextCursor, int unreadCount) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Evidence(String speakerId, String quote, int quoteStart, int quoteEnd, String signal,
                    String explanation, String kind, String messageId, String utteranceId, Integer startMs, Integer endMs, String callId) {}
    record RiskPoint(int evidenceIndex, int score, String reason) {}
    record Citation(String title, String summary, String version, String sourceLabel) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Recommendation(String kind, String title, String summary, String scenarioCode, String route) {}
    record Report(String reportId, Source sourceType, Instant sourceAt, Instant createdAt, Instant expiresAt,
                  String riskType, String level, int score, int peakScore, String decision, boolean partial,
                  List<Gap> gaps, List<String> reasons, List<Evidence> evidence, List<RiskPoint> trajectory,
                  List<String> advice, List<Citation> citations, List<Recommendation> recommendations) {}
}
