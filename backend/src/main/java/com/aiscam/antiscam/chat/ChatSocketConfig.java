package com.aiscam.antiscam.chat;

import com.aiscam.antiscam.auth.service.LoginSessions;
import com.aiscam.antiscam.auth.web.dto.Account;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration
@EnableWebSocket
class ChatSocketConfig implements WebSocketConfigurer {
    private final ChatSocket socket;
    private final LoginSessions sessions;

    ChatSocketConfig(ChatSocket socket, LoginSessions sessions) {
        this.socket = socket;
        this.sessions = sessions;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/anti.scam/v1/chat/ws").addInterceptors(new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler handler, Map<String, Object> attributes) {
                if (!(request instanceof ServletServerHttpRequest servlet) || request.getHeaders().getOrigin() == null) {
                    response.setStatusCode(HttpStatus.FORBIDDEN);
                    return false;
                }
                var http = servlet.getServletRequest();
                var session = http.getSession(false);
                if (session == null || !(request.getPrincipal() instanceof Authentication authentication)
                        || !(authentication.getPrincipal() instanceof Account account)
                        || !sessions.activeUserSession(session, session.getId(), account)) {
                    response.setStatusCode(HttpStatus.UNAUTHORIZED);
                    return false;
                }
                var token = sessions.loadToken(http);
                if (token == null) {
                    response.setStatusCode(HttpStatus.FORBIDDEN);
                    return false;
                }
                attributes.put(ChatSocket.HANDSHAKE, new ChatSocket.Handshake(session, session.getId(), account, token.getToken()));
                return true;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler handler, Exception exception) {}
        });
    }
}
