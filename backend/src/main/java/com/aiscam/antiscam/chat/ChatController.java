package com.aiscam.antiscam.chat;

import static com.aiscam.antiscam.chat.ChatModels.*;
import static com.aiscam.antiscam.chat.ChatService.id;

import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.api.ApiResponse;
import com.aiscam.antiscam.common.error.ApiException;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpSession;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/anti.scam/v1/chat")
class ChatController {
    private static final String SEARCH_WINDOW = ChatController.class.getName() + ".search";
    private final ChatService chat;
    private final ChatAudio audio;

    ChatController(ChatService chat, ChatAudio audio) {
        this.chat = chat;
        this.audio = audio;
    }

    @GetMapping("/consent")
    ApiResponse<Consent> consent(@AuthenticationPrincipal Account account) {
        return ApiResponse.ok(chat.consent(id(account.id())));
    }

    @PutMapping("/consent")
    ApiResponse<Consent> updateConsent(@AuthenticationPrincipal Account account, @Valid @RequestBody ConsentWrite body) {
        return ApiResponse.ok(chat.updateConsent(id(account.id()), body));
    }

    @GetMapping("/users")
    ApiResponse<Lookup> lookup(@AuthenticationPrincipal Account account, @RequestParam String username, HttpSession session) {
        synchronized (WebUtils.getSessionMutex(session)) {
            long now = System.currentTimeMillis();
            var previous = (SearchWindow) session.getAttribute(SEARCH_WINDOW);
            int count = previous == null || now - previous.startedAt() >= 30_000 ? 0 : previous.count();
            if (count >= 20) throw new ApiException(429, "RATE_LIMITED", "搜索过于频繁，请稍后重试");
            session.setAttribute(SEARCH_WINDOW, new SearchWindow(count == 0 ? now : previous.startedAt(), count + 1));
        }
        return ApiResponse.ok(chat.lookup(id(account.id()), username));
    }

    @GetMapping("/friend-requests")
    ApiResponse<Page<Invite>> invites(@AuthenticationPrincipal Account account,
            @RequestParam(required = false) Direction direction, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(chat.invites(id(account.id()), direction, cursor, limit));
    }

    @PostMapping("/friend-requests")
    ApiResponse<Invite> requestFriend(@AuthenticationPrincipal Account account, @Valid @RequestBody InviteCreate body) {
        return ApiResponse.ok(chat.requestFriend(id(account.id()), body.userId(), body.requestKey()));
    }

    @PostMapping("/friend-requests/{inviteId}/decision")
    ApiResponse<Invite> decide(@AuthenticationPrincipal Account account, @PathVariable String inviteId,
            @Valid @RequestBody InviteDecision body) {
        return ApiResponse.ok(chat.decide(id(account.id()), id(inviteId), body));
    }

    @GetMapping("/friends")
    ApiResponse<Page<Friend>> friends(@AuthenticationPrincipal Account account, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(chat.friends(id(account.id()), cursor, limit));
    }

    @DeleteMapping("/friends/{userId}")
    ApiResponse<Done> removeFriend(@AuthenticationPrincipal Account account, @PathVariable String userId,
            @RequestParam String dialogId, @RequestParam String requestNo) {
        return ApiResponse.ok(chat.removeFriend(id(account.id()), id(userId), id(dialogId), id(requestNo)));
    }

    @GetMapping("/dialogs")
    ApiResponse<Page<Dialog>> dialogs(@AuthenticationPrincipal Account account, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(chat.dialogs(id(account.id()), cursor, limit));
    }

    @GetMapping("/dialogs/{dialogId}/messages")
    ApiResponse<MessagePage> messages(@AuthenticationPrincipal Account account, @PathVariable String dialogId,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String afterSeq,
            @RequestParam(required = false) String throughSeq, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(chat.messages(id(account.id()), id(dialogId), cursor, afterSeq, throughSeq, limit));
    }

    @PutMapping("/dialogs/{dialogId}/read")
    ApiResponse<Read> markRead(@AuthenticationPrincipal Account account, @PathVariable String dialogId,
            @Valid @RequestBody Read body) {
        return ApiResponse.ok(chat.markRead(id(account.id()), id(dialogId), body));
    }

    @GetMapping("/messages/{messageId}")
    ApiResponse<Message> getMessage(@AuthenticationPrincipal Account account, @PathVariable String messageId) {
        return ApiResponse.ok(chat.getMessage(id(account.id()), id(messageId)));
    }

    @PostMapping(path = "/dialogs/{dialogId}/voice-messages", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ApiResponse<Message> sendVoice(@AuthenticationPrincipal Account account, @PathVariable String dialogId,
            @RequestParam String requestKey, @RequestParam("audio") MultipartFile upload) {
        long actor = id(account.id());
        long dialog = id(dialogId);
        chat.checkVoiceAccess(actor, dialog);
        return ApiResponse.ok(chat.sendVoice(actor, dialog, requestKey, audio.decode(upload)));
    }

    @GetMapping("/messages/{messageId}/audio")
    ResponseEntity<Resource> playVoice(@AuthenticationPrincipal Account account, @PathVariable String messageId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .contentType(MediaType.parseMediaType("audio/wav"))
                .body(new ByteArrayResource(chat.voice(id(account.id()), id(messageId))));
    }

    @PutMapping("/messages/{messageId}/played")
    ApiResponse<Done> markVoicePlayed(@AuthenticationPrincipal Account account, @PathVariable String messageId) {
        return ApiResponse.ok(chat.markVoicePlayed(id(account.id()), id(messageId)));
    }

    @DeleteMapping("/messages/{messageId}")
    ApiResponse<Done> hideMessage(@AuthenticationPrincipal Account account, @PathVariable String messageId) {
        return ApiResponse.ok(chat.hideMessage(id(account.id()), id(messageId)));
    }

    private record SearchWindow(long startedAt, int count) implements java.io.Serializable {}
}
