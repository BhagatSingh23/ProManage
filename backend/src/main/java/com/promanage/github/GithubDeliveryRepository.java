package com.promanage.github;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class GithubDeliveryRepository {

    public record NewDelivery(
        UUID id,
        UUID projectId,
        UUID connectionId,
        String deliveryId,
        String eventType,
        Long githubRepoId,
        String repoFullName,
        String actorLogin,
        byte[] rawPayload,
        Instant receivedAt
    ) {}

    public record DeliveryRow(
        UUID id,
        UUID projectId,
        UUID connectionId,
        String deliveryId,
        String eventType,
        Long githubRepoId,
        String repoFullName,
        String actorLogin,
        String status,
        UUID outboxEventId,
        byte[] rawPayload,
        Instant receivedAt
    ) {}

    public record TeamStatusRow(
        UUID id,
        UUID deliveryId,
        UUID teamId,
        String status,
        int attempts,
        UUID messageId
    ) {}

    private static final String DELIVERY_COLUMNS = """
        id, project_id, connection_id, delivery_id, event_type, github_repo_id,
        repo_full_name, actor_login, status, outbox_event_id, raw_payload, received_at
        """;

    private static final RowMapper<DeliveryRow> DELIVERY_ROW_MAPPER = (rs, rowNum) -> new DeliveryRow(
        rs.getObject("id", UUID.class),
        rs.getObject("project_id", UUID.class),
        rs.getObject("connection_id", UUID.class),
        rs.getString("delivery_id"),
        rs.getString("event_type"),
        rs.getObject("github_repo_id", Long.class),
        rs.getString("repo_full_name"),
        rs.getString("actor_login"),
        rs.getString("status"),
        rs.getObject("outbox_event_id", UUID.class),
        rs.getBytes("raw_payload"),
        rs.getTimestamp("received_at").toInstant()
    );

    private final JdbcTemplate jdbcTemplate;

    public GithubDeliveryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @return true when the row was inserted, false when (connection_id, delivery_id) already exists
     */
    public boolean insertIfAbsent(NewDelivery delivery) {
        int rows = jdbcTemplate.update(
            """
            INSERT INTO github_deliveries (
                id, project_id, connection_id, delivery_id, event_type,
                github_repo_id, repo_full_name, actor_login, status, raw_payload, received_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RECEIVED', ?, ?)
            ON CONFLICT (connection_id, delivery_id) DO NOTHING
            """,
            delivery.id(),
            delivery.projectId(),
            delivery.connectionId(),
            delivery.deliveryId(),
            delivery.eventType(),
            delivery.githubRepoId(),
            delivery.repoFullName(),
            delivery.actorLogin(),
            delivery.rawPayload(),
            Timestamp.from(delivery.receivedAt())
        );
        return rows == 1;
    }

    public void attachOutboxEvent(UUID deliveryId, UUID outboxEventId) {
        jdbcTemplate.update(
            "UPDATE github_deliveries SET outbox_event_id = ? WHERE id = ?",
            outboxEventId,
            deliveryId
        );
    }

    public Optional<DeliveryRow> findById(UUID id) {
        List<DeliveryRow> rows = jdbcTemplate.query(
            "SELECT " + DELIVERY_COLUMNS + " FROM github_deliveries WHERE id = ?",
            DELIVERY_ROW_MAPPER,
            id
        );
        return rows.stream().findFirst();
    }

    public int markStatus(UUID id, String status, Instant at) {
        return jdbcTemplate.update(
            """
            UPDATE github_deliveries
            SET status = ?, routed_at = CASE WHEN ? IN ('ROUTED', 'UNASSIGNED', 'IGNORED') THEN ? ELSE routed_at END
            WHERE id = ?
            """,
            status,
            status,
            Timestamp.from(at),
            id
        );
    }

    public void recordError(UUID id, String error) {
        jdbcTemplate.update(
            "UPDATE github_deliveries SET last_error = ? WHERE id = ?",
            truncate(error),
            id
        );
    }

    public Optional<TeamStatusRow> findTeamStatus(UUID deliveryId, UUID teamId) {
        List<TeamStatusRow> rows = jdbcTemplate.query(
            """
            SELECT id, delivery_id, team_id, status, attempts, message_id
            FROM github_delivery_team_status
            WHERE delivery_id = ? AND team_id = ?
            """,
            (rs, rowNum) -> new TeamStatusRow(
                rs.getObject("id", UUID.class),
                rs.getObject("delivery_id", UUID.class),
                rs.getObject("team_id", UUID.class),
                rs.getString("status"),
                rs.getInt("attempts"),
                rs.getObject("message_id", UUID.class)
            ),
            deliveryId,
            teamId
        );
        return rows.stream().findFirst();
    }

    public List<TeamStatusRow> listTeamStatuses(UUID deliveryId) {
        return jdbcTemplate.query(
            """
            SELECT id, delivery_id, team_id, status, attempts, message_id
            FROM github_delivery_team_status
            WHERE delivery_id = ?
            ORDER BY created_at ASC
            """,
            (rs, rowNum) -> new TeamStatusRow(
                rs.getObject("id", UUID.class),
                rs.getObject("delivery_id", UUID.class),
                rs.getObject("team_id", UUID.class),
                rs.getString("status"),
                rs.getInt("attempts"),
                rs.getObject("message_id", UUID.class)
            ),
            deliveryId
        );
    }

    /**
     * @return true when this call inserted the row (and should therefore enqueue the work)
     */
    public boolean insertTeamStatusIfAbsent(UUID projectId, UUID deliveryId, UUID teamId, String status) {
        int rows = jdbcTemplate.update(
            """
            INSERT INTO github_delivery_team_status (id, project_id, delivery_id, team_id, status)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (delivery_id, team_id) DO NOTHING
            """,
            UUID.randomUUID(),
            projectId,
            deliveryId,
            teamId,
            status
        );
        return rows == 1;
    }

    public void markTeamDelivered(UUID deliveryId, UUID teamId, UUID messageId) {
        jdbcTemplate.update(
            """
            UPDATE github_delivery_team_status
            SET status = 'DELIVERED', message_id = ?, last_error = NULL, updated_at = now()
            WHERE delivery_id = ? AND team_id = ?
            """,
            messageId,
            deliveryId,
            teamId
        );
    }

    public void markTeamSkipped(UUID deliveryId, UUID teamId, String reason) {
        jdbcTemplate.update(
            """
            UPDATE github_delivery_team_status
            SET status = 'SKIPPED_TEAM_ARCHIVED', last_error = ?, updated_at = now()
            WHERE delivery_id = ? AND team_id = ?
            """,
            truncate(reason),
            deliveryId,
            teamId
        );
    }

    /**
     * Records a failed attempt. Sets {@code DEAD} when this was the last allowed attempt.
     */
    public int markTeamFailed(UUID deliveryId, UUID teamId, String error, int maxAttempts) {
        List<Integer> attempts = jdbcTemplate.query(
            """
            UPDATE github_delivery_team_status
            SET attempts = attempts + 1,
                status = CASE WHEN attempts + 1 >= ? THEN 'DEAD' ELSE 'FAILED' END,
                last_error = ?,
                updated_at = now()
            WHERE delivery_id = ? AND team_id = ?
            RETURNING attempts
            """,
            (rs, rowNum) -> rs.getInt("attempts"),
            maxAttempts,
            truncate(error),
            deliveryId,
            teamId
        );
        return attempts.isEmpty() ? 0 : attempts.get(0);
    }

    public void markTeamDead(UUID deliveryId, UUID teamId, String error) {
        jdbcTemplate.update(
            """
            UPDATE github_delivery_team_status
            SET status = 'DEAD', last_error = ?, updated_at = now()
            WHERE delivery_id = ? AND team_id = ?
            """,
            truncate(error),
            deliveryId,
            teamId
        );
    }

    /**
     * Locks deliveries that need routing work. That is a delivery with no outbox row yet, or
     * one whose outbox event has already finished (ingested in Phase 4a-i, before routing
     * existed). Rows are ordered and locked with SKIP LOCKED so sweeps do not fight.
     */
    public List<DeliveryRow> lockStuckReceived(Instant olderThan, int limit) {
        return jdbcTemplate.query(
            """
            SELECT d.id, d.project_id, d.connection_id, d.delivery_id, d.event_type,
                   d.github_repo_id, d.repo_full_name, d.actor_login, d.status,
                   d.outbox_event_id, d.raw_payload, d.received_at
            FROM github_deliveries d
            LEFT JOIN outbox_events o ON o.id = d.outbox_event_id
            WHERE d.status = 'RECEIVED'
              AND d.received_at < ?
              AND (d.outbox_event_id IS NULL OR o.status = 'DONE')
            ORDER BY d.received_at ASC
            LIMIT ?
            FOR UPDATE OF d SKIP LOCKED
            """,
            DELIVERY_ROW_MAPPER,
            Timestamp.from(olderThan),
            limit
        );
    }

    public long countByConnectionId(UUID connectionId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM github_deliveries WHERE connection_id = ?",
            Long.class,
            connectionId
        );
        return count == null ? 0L : count;
    }

    public long countByDeliveryId(UUID projectId, String deliveryId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM github_deliveries WHERE project_id = ? AND delivery_id = ?",
            Long.class,
            projectId,
            deliveryId
        );
        return count == null ? 0L : count;
    }

    /** Retention: payloads are dropped only after routing finished. */
    public int purgePayloads(Instant cutoff) {
        return jdbcTemplate.update(
            """
            UPDATE github_deliveries
            SET raw_payload = NULL, payload_purged_at = now()
            WHERE raw_payload IS NOT NULL
              AND status <> 'RECEIVED'
              AND received_at < ?
            """,
            Timestamp.from(cutoff)
        );
    }

    /** Retention: dedupe rows outlive payloads (400 days by default). */
    public int deleteDeliveriesReceivedBefore(Instant cutoff) {
        return jdbcTemplate.update(
            """
            DELETE FROM github_deliveries
            WHERE received_at < ?
              AND status <> 'RECEIVED'
            """,
            Timestamp.from(cutoff)
        );
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= 2000 ? error : error.substring(0, 2000);
    }
}
