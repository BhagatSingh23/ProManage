package com.promanage.admin;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.web.PageResponse;
import com.promanage.config.AppProperties;
import com.promanage.user.GlobalRole;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminOutboxService {

    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    private final AppProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final Clock clock;

    public AdminOutboxService(
        JdbcTemplate jdbcTemplate,
        AuditService auditService,
        AppProperties properties,
        ObjectProvider<StringRedisTemplate> redisTemplateProvider,
        Clock clock
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.properties = properties;
        this.redisTemplateProvider = redisTemplateProvider;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminDtos.DeadOutboxEventResponse> listDeadEvents(
        AuthenticatedUser actor,
        int page,
        int size
    ) {
        requirePm(actor);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Long.class
        );
        long totalElements = total == null ? 0L : total;
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / safeSize);

        List<AdminDtos.DeadOutboxEventResponse> items = jdbcTemplate.query(
            """
            SELECT id, project_id, aggregate_type, aggregate_id, partition_key, event_type,
                   attempts, max_attempts, last_error, created_at, processed_at
            FROM outbox_events
            WHERE status = 'DEAD'
            ORDER BY created_at DESC, id DESC
            LIMIT ? OFFSET ?
            """,
            (rs, rowNum) -> new AdminDtos.DeadOutboxEventResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("aggregate_type"),
                rs.getString("aggregate_id"),
                rs.getString("partition_key"),
                rs.getString("event_type"),
                rs.getInt("attempts"),
                rs.getInt("max_attempts"),
                rs.getString("last_error"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("processed_at") == null ? null : rs.getTimestamp("processed_at").toInstant()
            ),
            safeSize,
            safePage * safeSize
        );

        return new PageResponse<>(items, safePage, safeSize, totalElements, totalPages);
    }

    @Transactional(readOnly = true)
    public AdminDtos.DlqSummaryResponse getDlqSummary(AuthenticatedUser actor) {
        requirePm(actor);
        Long deadCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Long.class
        );
        String dlqKey = properties.getOutbox().getRedis().getDlqStream();
        long streamLen = 0L;
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis != null) {
            try {
                Long len = redis.opsForStream().size(dlqKey);
                streamLen = len == null ? 0L : len;
            } catch (Exception ignored) {
                streamLen = 0L;
            }
        }
        return new AdminDtos.DlqSummaryResponse(
            deadCount == null ? 0L : deadCount,
            streamLen,
            dlqKey,
            "Inspection/history stream only; retries replay from Postgres outbox_events."
        );
    }

    @Transactional
    public void retryDeadEvent(AuthenticatedUser actor, UUID eventId, String ipAddress) {
        requirePm(actor);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            "SELECT id, project_id, status, event_type FROM outbox_events WHERE id = ? FOR UPDATE",
            eventId
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Outbox event not found.");
        }
        Map<String, Object> row = rows.getFirst();
        String status = (String) row.get("status");
        if (!"DEAD".equals(status)) {
            throw new ApiException(
                HttpStatus.CONFLICT,
                "about:blank",
                "Invalid Event State",
                "Only DEAD outbox events can be retried (current status: " + status + ")."
            );
        }

        Timestamp now = Timestamp.from(clock.instant());
        jdbcTemplate.update(
            """
            UPDATE outbox_events
            SET status = 'PENDING',
                attempts = 0,
                next_attempt_at = ?,
                last_error = NULL,
                locked_by = NULL,
                locked_at = NULL,
                processed_at = NULL
            WHERE id = ?
            """,
            now,
            eventId
        );

        UUID projectId = (UUID) row.get("project_id");
        String eventType = (String) row.get("event_type");
        auditService.record(
            projectId,
            actor.userId(),
            actor.email(),
            "OUTBOX_EVENT_RETRIED",
            "OUTBOX_EVENT",
            eventId.toString(),
            ipAddress,
            Map.of("eventType", eventType == null ? "" : eventType)
        );
    }

    private static void requirePm(AuthenticatedUser actor) {
        if (actor.globalRole() != GlobalRole.PM) {
            throw new ApiException(HttpStatus.FORBIDDEN, "about:blank", "Forbidden", "PM role required.");
        }
    }
}
