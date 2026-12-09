package com.promanage.common.outbox;

import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class Phase1DomainOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(Phase1DomainOutboxHandler.class);

    private static final Set<String> SUPPORTED = Set.of(
        OutboxEventType.PROJECT_CREATED,
        OutboxEventType.USER_ACTIVATED,
        OutboxEventType.USER_SUSPENDED,
        OutboxEventType.USER_REACTIVATED,
        OutboxEventType.EMPLOYEE_CREATED,
        OutboxEventType.EMPLOYEE_UPDATED,
        OutboxEventType.EMPLOYEE_LEFT,
        OutboxEventType.TEAM_CREATED,
        OutboxEventType.TEAM_RENAMED,
        OutboxEventType.TEAM_ARCHIVED,
        OutboxEventType.TEAM_MEMBER_ADDED,
        OutboxEventType.TEAM_MEMBER_ROLE_CHANGED,
        OutboxEventType.TEAM_MEMBER_REMOVED,
        OutboxEventType.TEAM_MEMBER_TRANSFERRED,
        OutboxEventType.TEAM_LEAD_CHANGED,
        OutboxEventType.PM_TRANSFERRED
    );

    @Override
    public boolean supports(String eventType) {
        return SUPPORTED.contains(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        log.info(
            "Recorded domain outbox event id={} type={} aggregate={}/{} partitionKey={}",
            event.id(),
            event.eventType(),
            event.aggregateType(),
            event.aggregateId(),
            event.partitionKey()
        );
    }
}
