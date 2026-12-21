package com.aiscam.antiscam.chat;

import com.aiscam.antiscam.auth.service.LoginSessions;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.event.LogoutSuccessEvent;
import org.springframework.security.core.session.AbstractSessionEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
class ChatSocket extends TextWebSocketHandler {
    static final String HANDSHAKE = ChatSocket.class.getName() + ".handshake";
    private static final int MAX_TEXT_BYTES = 24_576;
    private final ChatService chat;
    private final LoginSessions sessions;
    private final ObjectMapper json;
    private final ChatPresence presence;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();

    ChatSocket(ChatService chat, LoginSessions sessions, ObjectMapper json, ChatPresence presence) {
        this.chat = chat;
        this.sessions = sessions;
        this.json = json;
        this.presence = presence;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        socket.setTextMessageSizeLimit(MAX_TEXT_BYTES);
        var handshake = (Handshake) socket.getAttributes().remove(HANDSHAKE);
        if (handshake == null) {
            close(socket, CloseStatus.POLICY_VIOLATION);
            return;
        }
        clients.put(socket.getId(), new Client(new ConcurrentWebSocketSessionDecorator(socket, 5000, 65536), handshake));
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        var client = clients.get(socket.getId());
        if (client == null || !validate(client)) return;
        String requestKey = null;
        try {
            JsonNode frame = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(message.getPayload());
            if (!frame.isObject()) throw invalidFrame();
            var type = field(frame, "type");
            if (!client.bound) {
                if (!"session.bind".equals(type) || frame.size() != 2
                        || !MessageDigest.isEqual(field(frame, "csrfToken").getBytes(StandardCharsets.UTF_8),
                                client.handshake.csrfToken().getBytes(StandardCharsets.UTF_8))) {
                    throw new ApiException(403, "CSRF_INVALID", "聊天连接验证失败");
                }
                client.bound = true;
                send(client, Map.of("type", "session.ready", "serverAt", Instant.now()));
                return;
            }
            if ("ping".equals(type) && frame.size() == 2) {
                send(client, Map.of("type", "pong", "nonce", field(frame, "nonce")));
                return;
            }
            if ("presence.active".equals(type) && frame.size() == 1) {
                long accountId = ChatService.id(client.handshake.account().id());
                if (presence.activate(socket.getId(), accountId)) notifyFriends(accountId);
                return;
            }
            if ("presence.inactive".equals(type) && frame.size() == 1) {
                Long offline = presence.deactivate(socket.getId());
                if (offline != null) notifyFriends(offline);
                return;
            }
            if (!"message.send".equals(type) || frame.size() != 4) throw invalidFrame();
            requestKey = field(frame, "requestKey");
            var item = chat.sendText(ChatService.id(client.handshake.account().id()),
                    ChatService.id(field(frame, "dialogId")), requestKey, field(frame, "text"));
            send(client, Map.of("type", "message.ack", "requestKey", requestKey, "dialogId", item.dialogId(),
                    "messageId", item.messageId(), "seq", item.seq()));
        } catch (JsonProcessingException | ApiException error) {
            var failure = error instanceof ApiException apiError ? apiError : invalidFrame();
            var frame = new java.util.HashMap<String, Object>(Map.of("type", "error", "code", failure.code,
                    "message", failure.getMessage(), "requestId", UUID.randomUUID().toString()));
            if (requestKey != null && requestKey.matches("[0-9a-fA-F-]{36}")) frame.put("requestKey", requestKey);
            send(client, frame);
            if (!client.bound) close(socket, CloseStatus.POLICY_VIOLATION);
        }
    }

    @TransactionalEventListener
    public void publish(ChatService.Push push) {
        var accountId = Long.toString(push.actor());
        clients.values().forEach(client -> {
            if (client.bound && client.handshake.account().id().equals(accountId) && validate(client)) {
                send(client, push.frame());
            }
        });
    }

    @EventListener({AbstractSessionEvent.class, LogoutSuccessEvent.class})
    public void recheckSessions() {
        clients.values().forEach(this::validate);
    }

    @Scheduled(fixedDelay = 5000)
    void removeInvalidConnections() {
        clients.values().forEach(client -> {
            if (validate(client) && !client.bound && Duration.between(client.connected, Instant.now()).toSeconds() >= 10) {
                close(client.socket, CloseStatus.POLICY_VIOLATION);
            }
        });
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        disconnected(socket);
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable error) {
        close(socket, CloseStatus.SERVER_ERROR);
    }

    private boolean validate(Client client) {
        var info = client.handshake;
        if (sessions.activeUserSession(info.session, info.sessionId, info.account)) return true;
        close(client.socket, CloseStatus.POLICY_VIOLATION);
        return false;
    }

    private void send(Client client, Map<String, Object> frame) {
        try {
            client.socket.sendMessage(new TextMessage(json.writeValueAsString(frame)));
        } catch (IOException | IllegalStateException error) {
            close(client.socket, CloseStatus.SERVER_ERROR);
        }
    }

    private void disconnected(WebSocketSession socket) {
        clients.remove(socket.getId());
        Long offline = presence.deactivate(socket.getId());
        if (offline != null) notifyFriends(offline);
    }

    private void notifyFriends(long accountId) {
        var friendIds = new java.util.HashSet<String>();
        chat.friendIds(accountId).forEach(id -> friendIds.add(Long.toString(id)));
        if (friendIds.isEmpty()) return;
        Map<String, Object> frame = Map.of("type", "contact.changed");
        clients.values().forEach(client -> {
            if (client.bound && friendIds.contains(client.handshake.account().id()) && validate(client)) {
                send(client, frame);
            }
        });
    }

    private void close(WebSocketSession socket, CloseStatus status) {
        disconnected(socket);
        try { socket.close(status); }
        catch (IOException | IllegalStateException ignored) { }
    }

    private static String field(JsonNode frame, String name) {
        var value = frame.path(name);
        if (!value.isTextual() || value.textValue().isEmpty()) throw invalidFrame();
        return value.textValue();
    }

    private static ApiException invalidFrame() {
        return new ApiException(400, "VALIDATION_FAILED", "聊天消息格式无效");
    }

    record Handshake(HttpSession session, String sessionId, Account account, String csrfToken) {}
    private static final class Client {
        final WebSocketSession socket;
        final Handshake handshake;
        final Instant connected = Instant.now();
        volatile boolean bound;
        Client(WebSocketSession socket, Handshake handshake) {
            this.socket = socket;
            this.handshake = handshake;
        }
    }
}
