package com.promanage.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodic WebSocket session maintenance:
 * 1) Revalidates active sessions and room memberships against Postgres (30s backstop if a control event dropped).
 * 2) Sends {@code latestSeq} heartbeats and closes idle sessions past idle-timeout.
 */
@Component
public class ChatWsMaintenanceScheduler {

    private static final Logger log = LoggerFactory.getLogger(ChatWsMaintenanceScheduler.class);

    private final ChatWebSocketSessionRegistry sessionRegistry;

    public ChatWsMaintenanceScheduler(ChatWebSocketSessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
    }

    @Scheduled(fixedDelayString = "${app.chat.ws.revalidation-interval}")
    public void revalidateSessions() {
        try {
            sessionRegistry.revalidateActiveSessions();
        } catch (Exception ex) {
            log.warn("WebSocket periodic revalidation failed", ex);
        }
    }

    @Scheduled(fixedDelayString = "${app.chat.ws.heartbeat-interval}")
    public void heartbeatsAndIdleEviction() {
        try {
            sessionRegistry.sendHeartbeatsAndCloseIdle();
        } catch (Exception ex) {
            log.warn("WebSocket heartbeat/idle task failed", ex);
        }
    }
}
