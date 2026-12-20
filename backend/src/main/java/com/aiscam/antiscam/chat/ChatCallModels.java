package com.aiscam.antiscam.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

final class ChatCallModels {
    private ChatCallModels() {}

    enum State {
        RINGING, CONNECTING, ACTIVE, ENDED, CANCELED, REJECTED, MISSED, BUSY, FAILED;
        boolean live() { return this == RINGING || this == CONNECTING || this == ACTIVE; }
    }
    enum Action { ACCEPT, REJECT, CANCEL, HANGUP, STOP_RECORDING }
    record Dial(@NotBlank String dialogId, @NotBlank String deviceKey, @NotBlank String requestKey) {}
    record Change(@NotBlank String requestKey, @NotBlank String deviceKey, @NotBlank String expectedVersion,
                  @NotNull Action action) {}
    record Device(@NotBlank String deviceKey) {}
    record MediaReadiness(@NotBlank String deviceKey, @NotNull Boolean ready) {}
    record Disclosure(String version, boolean acknowledged) {}
    record DisclosureWrite(@NotBlank String version, @NotNull Boolean acknowledged) {}
    record RecordingChoice(@NotBlank String deviceKey, @NotBlank String requestKey,
                           @NotBlank String expectedVersion, @NotNull Boolean agreed) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Call(String callId, String dialogId, String callerId, String calleeId, String peerUsername,
                String version, State status, String recordingStatus, Instant dialedAt, Instant acceptedAt,
                Instant connectedAt, Instant endedAt, String endReason, long durationMs, boolean audioAvailable,
                boolean recordingEnabled, Boolean recordingAgreed, boolean peerRecordingAgreed) {}
    record Recording(String callId, String status, java.util.List<RecordingSlice> slices, java.util.List<ChatAnalysisModels.Gap> gaps) {}
    record RecordingSlice(String sliceId, String speakerId, int startMs, int endMs, String text, String status) {}
    record Credential(String appId, String roomKey, String rtcUid, String remoteRtcUid, String token, Instant expiresAt) {}
}
