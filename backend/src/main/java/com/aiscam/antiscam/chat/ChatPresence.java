package com.aiscam.antiscam.chat;

import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class ChatPresence {
    private final Map<String, Long> activeSockets = new HashMap<>();

    synchronized boolean online(long userId) {
        return activeSockets.containsValue(userId);
    }

    synchronized boolean activate(String socketId, long userId) {
        boolean wasOnline = online(userId);
        activeSockets.put(socketId, userId);
        return !wasOnline;
    }

    synchronized Long deactivate(String socketId) {
        Long userId = activeSockets.remove(socketId);
        return userId != null && !online(userId) ? userId : null;
    }
}
