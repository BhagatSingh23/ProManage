package com.promanage.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class ChatReconcilerOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatReconcilerOutboxHandler.class);

    private static final Set<String> SUPPORTED = Set.of(
        OutboxEventType.PROJECT_CREATED,
        OutboxEventType.USER_ACTIVATED,
        OutboxEventType.USER_SUSPENDED,
        OutboxEventType.USER_REACTIVATED,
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

    private final ChatReconcilerService reconcilerService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    public ChatReconcilerOutboxHandler(
        ChatReconcilerService reconcilerService,
        ObjectMapper objectMapper,
        JdbcTemplate jdbcTemplate
    ) {
        this.reconcilerService = reconcilerService;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean supports(String eventType) {
        return SUPPORTED.contains(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        JsonNode payload = parsePayload(event.payloadJson());
        UUID projectId = event.projectId() != null ? event.projectId() : tryParseUuid(payload.path("projectId").asText(null));

        switch (event.eventType()) {
            case OutboxEventType.PROJECT_CREATED -> {
                if (projectId != null) {
                    reconcilerService.reconcileLeadershipRoom(projectId, event.id());
                }
            }
            case OutboxEventType.TEAM_CREATED,
                 OutboxEventType.TEAM_ARCHIVED,
                 OutboxEventType.TEAM_MEMBER_ROLE_CHANGED,
                 OutboxEventType.TEAM_MEMBER_REMOVED -> {
                UUID teamId = resolveTeamId(payload, event);
                if (teamId != null) {
                    reconcilerService.reconcileTeamRoom(teamId, event.id());
                }
                if (projectId != null) {
                    reconcilerService.reconcileLeadershipRoom(projectId, event.id());
                }
            }
            case OutboxEventType.TEAM_RENAMED,
                 OutboxEventType.TEAM_MEMBER_ADDED -> {
                UUID teamId = resolveTeamId(payload, event);
                if (teamId != null) {
                    reconcilerService.reconcileTeamRoom(teamId, event.id());
                }
            }
            case OutboxEventType.TEAM_MEMBER_TRANSFERRED -> {
                UUID fromTeamId = tryParseUuid(payload.path("fromTeamId").asText(null));
                UUID toTeamId = tryParseUuid(payload.path("toTeamId").asText(null));
                if (fromTeamId != null && toTeamId != null && toTeamId.compareTo(fromTeamId) < 0) {
                    reconcilerService.reconcileTeamRoom(toTeamId, event.id());
                    reconcilerService.reconcileTeamRoom(fromTeamId, event.id());
                } else {
                    if (fromTeamId != null) {
                        reconcilerService.reconcileTeamRoom(fromTeamId, event.id());
                    }
                    if (toTeamId != null) {
                        reconcilerService.reconcileTeamRoom(toTeamId, event.id());
                    }
                }
                if (projectId != null) {
                    reconcilerService.reconcileLeadershipRoom(projectId, event.id());
                }
            }
            case OutboxEventType.TEAM_LEAD_CHANGED -> {
                UUID teamId = resolveTeamId(payload, event);
                if (teamId != null) {
                    reconcilerService.reconcileTeamRoom(teamId, event.id());
                }
                if (projectId != null) {
                    reconcilerService.reconcileLeadershipRoom(projectId, event.id());
                }
                UUID newLeadEmployeeId = tryParseUuid(payload.path("newLeadEmployeeId").asText(null));
                if (projectId != null && teamId != null) {
                    reconcilerService.recordLeadChangedSystemMessages(projectId, teamId, newLeadEmployeeId, event.id());
                }
            }
            case OutboxEventType.PM_TRANSFERRED -> {
                if (projectId != null) {
                    reconcilerService.reconcileProjectAndAllTeams(projectId, event.id());
                    UUID oldPmUserId = tryParseUuid(payload.path("oldPmUserId").asText(null));
                    UUID newPmUserId = tryParseUuid(payload.path("newPmUserId").asText(null));
                    reconcilerService.recordPmTransferredSystemMessages(projectId, oldPmUserId, newPmUserId, event.id());
                }
            }
            case OutboxEventType.USER_ACTIVATED,
                 OutboxEventType.USER_SUSPENDED,
                 OutboxEventType.USER_REACTIVATED -> {
                UUID userId = resolveUserId(payload, event);
                reconcilerService.reconcileUserAffectedRooms(userId, projectId, event.id());
            }
            case OutboxEventType.EMPLOYEE_LEFT -> {
                UUID employeeId = tryParseUuid(payload.path("employeeId").asText(null));
                if (employeeId == null) {
                    employeeId = tryParseUuid(event.aggregateId());
                }
                UUID userId = findUserIdForEmployee(employeeId);
                if (userId != null) {
                    reconcilerService.reconcileUserAffectedRooms(userId, projectId, event.id());
                } else if (projectId != null) {
                    reconcilerService.reconcileProjectAndAllTeams(projectId, event.id());
                }
            }
            default -> log.debug("Ignoring unsupported chat reconciliation eventType={}", event.eventType());
        }
    }

    private JsonNode parsePayload(String json) {
        if (!StringUtils.hasText(json)) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid outbox JSON payload", ex);
        }
    }

    private UUID resolveTeamId(JsonNode payload, OutboxEventRecord event) {
        UUID fromPayload = tryParseUuid(payload.path("teamId").asText(null));
        if (fromPayload != null) {
            return fromPayload;
        }
        return "TEAM".equals(event.aggregateType()) ? tryParseUuid(event.aggregateId()) : null;
    }

    private UUID resolveUserId(JsonNode payload, OutboxEventRecord event) {
        UUID fromPayload = tryParseUuid(payload.path("userId").asText(null));
        if (fromPayload != null) {
            return fromPayload;
        }
        return "USER".equals(event.aggregateType()) ? tryParseUuid(event.aggregateId()) : null;
    }

    private UUID findUserIdForEmployee(UUID employeeId) {
        if (employeeId == null) {
            return null;
        }
        var ids = jdbcTemplate.queryForList(
            "SELECT user_id FROM employees WHERE id = ?",
            UUID.class,
            employeeId
        );
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private UUID tryParseUuid(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
