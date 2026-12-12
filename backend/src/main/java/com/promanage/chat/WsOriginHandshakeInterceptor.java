package com.promanage.chat;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * Origin policy for the chat socket.
 *
 * <p>Native clients (Flutter desktop and mobile) do not send an {@code Origin}
 * header, so a handshake without one is accepted and authenticated by the
 * single-use ticket. Browser clients must match one of
 * {@code app.chat.ws.allowed-origins}; the list is empty by default, which means
 * no browser origin is accepted. Wildcards are supported only as a leading
 * {@code *} or a single {@code *} segment, for example
 * {@code https://*.promanage.example}.</p>
 */
public class WsOriginHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(WsOriginHandshakeInterceptor.class);

    private final List<String> allowedOrigins;

    public WsOriginHandshakeInterceptor(List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
    }

    @Override
    public boolean beforeHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        java.util.Map<String, Object> attributes
    ) {
        String origin = request.getHeaders().getOrigin();
        if (origin == null || origin.isBlank()) {
            return true;
        }
        if (isAllowed(origin)) {
            return true;
        }
        log.info("Rejected WebSocket handshake from disallowed origin (host={})", origin);
        response.setStatusCode(HttpStatus.FORBIDDEN);
        return false;
    }

    @Override
    public void afterHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        Exception exception
    ) {
        // No-op.
    }

    boolean isAllowed(String origin) {
        for (String pattern : allowedOrigins) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            if (pattern.equals("*")) {
                return true;
            }
            String regex = java.util.regex.Pattern.quote(pattern.trim()).replace("*", "\\E.*\\Q");
            if (origin.matches(regex)) {
                return true;
            }
        }
        return false;
    }
}
