package com.promanage.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodic safety sweep that self-heals {@code chat_rooms} and {@code chat_members}
 * if any domain outbox events arrived out of order or were delayed.
 */
@Component
public class ChatReconcilerScheduler {

    private static final Logger log = LoggerFactory.getLogger(ChatReconcilerScheduler.class);

    private final ChatReconcilerService reconcilerService;

    public ChatReconcilerScheduler(ChatReconcilerService reconcilerService) {
        this.reconcilerService = reconcilerService;
    }

    @Scheduled(fixedDelayString = "${app.chat.reconcile-sweep-interval}")
    public void scheduledSweep() {
        try {
            reconcilerService.reconcileAllProjects();
        } catch (Exception ex) {
            log.error("Periodic chat reconciliation sweep failed", ex);
        }
    }
}
