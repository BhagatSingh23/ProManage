package com.promanage.team;

import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Consumes {@code TEAM_DELETED} events.
 *
 * <p>The team row, its memberships and its tasks are removed inside the delete
 * transaction, so nothing is left to clean up here. This handler exists so the event has a
 * registered consumer and does not fail with "No outbox handler registered".
 */
@Component
public class TeamDeletedOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(TeamDeletedOutboxHandler.class);

    @Override
    public boolean supports(String eventType) {
        return OutboxEventType.TEAM_DELETED.equals(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        log.info("Team deleted event consumed: eventId={}", event.id());
    }
}
