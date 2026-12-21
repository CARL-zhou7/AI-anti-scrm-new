package com.aiscam.antiscam.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

final class ChatModels {
    private ChatModels() {}

    record UserView(String userId, String username) {}
    record Match(UserView user, String relation) {}
    record Lookup(List<Match> matches) {}
    record Consent(boolean recording, boolean transcription, boolean analysis, String policyVersion,
                   String version, boolean requiresReview) {}
    record ConsentWrite(@NotNull Boolean recording, @NotNull Boolean transcription, @NotNull Boolean analysis,
                        @NotBlank String policyVersion, @NotBlank String expectedVersion, @NotBlank String requestKey) {}
    enum Action { ACCEPT, REJECT }
    enum Direction { INCOMING, OUTGOING }
    record InviteCreate(@NotBlank String userId, @NotBlank String requestKey) {}
    record InviteDecision(@NotNull Action action, @NotBlank String requestKey) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Invite(String inviteId, UserView applicant, UserView recipient, String status, Instant createdAt,
                  String dialogId) {}
    record Friend(UserView user, String dialogId, String requestNo, boolean online) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Dialog(String dialogId, UserView peer, boolean active, String lastSeq, String readSeq,
                  String peerReadSeq, int unreadCount, Message lastVisible) {}
    record Read(@NotBlank String readSeq) {}
    record Done(boolean done) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Message(String messageId, String dialogId, String seq, String authorId, Instant sentAt,
                   String kind, String text, Integer durationMs, String callId, Boolean voicePlayed) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record MessagePage(List<Message> items, boolean hasMore, String throughSeq, String scannedThrough,
                       String nextCursor) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Page<T>(List<T> items, boolean hasMore, String nextCursor) {}
}
