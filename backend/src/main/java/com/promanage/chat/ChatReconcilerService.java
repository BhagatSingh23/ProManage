package com.promanage.chat;

import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamRepository;
import com.promanage.team.TeamStatus;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * State-based, idempotent reconciler that diffs desired chat membership in Postgres
 * against {@code chat_rooms} and {@code chat_members}, emitting deterministic
 * {@code CHAT_SYSTEM_MESSAGE} outbox events inside the same transaction.
 */
@Service
public class ChatReconcilerService {

    private static final int ADVISORY_NS_TEAM = 3001;
    private static final int ADVISORY_NS_LEADERSHIP = 3002;

    private final JdbcTemplate jdbcTemplate;
    private final TeamRepository teamRepository;
    private final ChatRoomRepository chatRoomRepository;
    private final OutboxPublisher outboxPublisher;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public ChatReconcilerService(
        JdbcTemplate jdbcTemplate,
        TeamRepository teamRepository,
        ChatRoomRepository chatRoomRepository,
        OutboxPublisher outboxPublisher,
        ApplicationEventPublisher eventPublisher,
        Clock clock
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.teamRepository = teamRepository;
        this.chatRoomRepository = chatRoomRepository;
        this.outboxPublisher = outboxPublisher;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional
    public void reconcileAllProjects() {
        List<UUID> projectIds = jdbcTemplate.queryForList(
            "SELECT id FROM projects ORDER BY created_at ASC",
            UUID.class
        );
        for (UUID projectId : projectIds) {
            reconcileProjectAndAllTeams(projectId, null);
        }
    }

    @Transactional
    public void reconcileProjectAndAllTeams(UUID projectId, UUID sourceEventId) {
        if (projectId == null || !projectExists(projectId)) {
            return;
        }
        List<TeamEntity> teams = new ArrayList<>(teamRepository.findAllByProjectIdOrderByNameAsc(projectId));
        teams.sort(Comparator.comparing(TeamEntity::getId));
        for (TeamEntity team : teams) {
            reconcileTeamRoom(team.getId(), sourceEventId);
        }
        reconcileLeadershipRoom(projectId, sourceEventId);
    }

    @Transactional
    public void reconcileTeamRoom(UUID teamId, UUID sourceEventId) {
        if (teamId == null) {
            return;
        }
        acquireAdvisoryLock(ADVISORY_NS_TEAM, teamId);

        TeamEntity team = teamRepository.findById(teamId).orElse(null);
        if (team == null) {
            return;
        }

        UUID projectId = team.getProjectId();
        Instant now = Instant.now(clock);
        ChatRoomStatus desiredStatus = team.getStatus() == TeamStatus.ARCHIVED
            ? ChatRoomStatus.READ_ONLY
            : ChatRoomStatus.ACTIVE;

        RoomSyncResult roomSync = ensureOrUpdateTeamRoom(team, desiredStatus, now, sourceEventId);
        UUID roomId = roomSync.roomId();

        Set<UUID> desiredMembers = new LinkedHashSet<>(queryDesiredTeamMemberUserIds(teamId, projectId));
        UUID activePmUserId = queryActivePmUserId(projectId).orElse(null);
        reconcileMembersDiff(
            projectId,
            roomId,
            desiredMembers,
            now,
            sourceEventId,
            roomSync.created() ? activePmUserId : null
        );
    }

    @Transactional
    public void reconcileLeadershipRoom(UUID projectId, UUID sourceEventId) {
        if (projectId == null || !projectExists(projectId)) {
            return;
        }
        acquireAdvisoryLock(ADVISORY_NS_LEADERSHIP, projectId);

        Instant now = Instant.now(clock);
        RoomSyncResult roomSync = ensureLeadershipRoom(projectId, now, sourceEventId);
        UUID roomId = roomSync.roomId();

        Set<UUID> desiredMembers = new LinkedHashSet<>(queryDesiredLeadershipUserIds(projectId));
        UUID activePmUserId = queryActivePmUserId(projectId).orElse(null);
        reconcileMembersDiff(
            projectId,
            roomId,
            desiredMembers,
            now,
            sourceEventId,
            roomSync.created() ? activePmUserId : null
        );
    }

    @Transactional
    public void reconcileUserAffectedRooms(UUID userId, UUID knownProjectId, UUID sourceEventId) {
        if (userId == null) {
            return;
        }
        Set<UUID> projectIds = new LinkedHashSet<>();
        if (knownProjectId != null) {
            projectIds.add(knownProjectId);
        }

        // Include teams where the user currently holds an active membership or is currently in chat_members
        List<UUID> teamIds = new ArrayList<>(jdbcTemplate.queryForList(
            """
            SELECT DISTINCT team_id
            FROM (
                SELECT tm.team_id
                FROM team_memberships tm
                JOIN employees e ON e.id = tm.employee_id
                WHERE e.user_id = ? AND tm.status = 'ACTIVE'
                UNION
                SELECT cr.team_id
                FROM chat_members cm
                JOIN chat_rooms cr ON cr.id = cm.room_id
                WHERE cm.user_id = ? AND cr.team_id IS NOT NULL
            ) affected
            ORDER BY team_id ASC
            """,
            UUID.class,
            userId,
            userId
        ));

        // If user is an active PM on any project, reconcile all teams of those projects
        List<UUID> pmProjectIds = jdbcTemplate.queryForList(
            """
            SELECT project_id
            FROM project_memberships
            WHERE user_id = ? AND role = 'PM' AND status = 'ACTIVE'
            """,
            UUID.class,
            userId
        );
        projectIds.addAll(pmProjectIds);

        List<UUID> empProjects = jdbcTemplate.queryForList(
            "SELECT project_id FROM employees WHERE user_id = ?",
            UUID.class,
            userId
        );
        projectIds.addAll(empProjects);

        for (UUID pid : pmProjectIds) {
            for (TeamEntity team : teamRepository.findAllByProjectIdOrderByNameAsc(pid)) {
                if (!teamIds.contains(team.getId())) {
                    teamIds.add(team.getId());
                }
            }
        }

        teamIds.sort(UUID::compareTo);
        for (UUID teamId : teamIds) {
            reconcileTeamRoom(teamId, sourceEventId);
        }

        List<UUID> sortedProjects = new ArrayList<>(projectIds);
        sortedProjects.sort(UUID::compareTo);
        for (UUID pid : sortedProjects) {
            reconcileLeadershipRoom(pid, sourceEventId);
        }
    }

    @Transactional
    public void recordLeadChangedSystemMessages(
        UUID projectId,
        UUID teamId,
        UUID newLeadEmployeeId,
        UUID sourceEventId
    ) {
        if (projectId == null || teamId == null) {
            return;
        }
        TeamEntity team = teamRepository.findById(teamId).orElse(null);
        if (team == null) {
            return;
        }
        String leadName = queryEmployeeFullName(newLeadEmployeeId).orElse("A team member");
        String body = leadName + " is now the team lead for " + team.getName() + ".";

        chatRoomRepository.findByTeamId(teamId).ifPresent(teamRoom -> enqueueSystemMessage(
            projectId,
            teamRoom.getId(),
            sourceEventId,
            "LEAD_CHANGED",
            teamId.toString(),
            body
        ));
        chatRoomRepository.findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP).ifPresent(leadRoom ->
            enqueueSystemMessage(
                projectId,
                leadRoom.getId(),
                sourceEventId,
                "LEAD_CHANGED",
                teamId.toString(),
                body
            )
        );
    }

    @Transactional
    public void recordPmTransferredSystemMessages(
        UUID projectId,
        UUID oldPmUserId,
        UUID newPmUserId,
        UUID sourceEventId
    ) {
        if (projectId == null || !projectExists(projectId)) {
            return;
        }
        String oldPmName = queryUserFullName(oldPmUserId).orElse("Previous PM");
        String newPmName = queryUserFullName(newPmUserId).orElse("New PM");
        String body = "Project Manager transferred from " + oldPmName + " to " + newPmName + ".";

        List<ChatRoomEntity> rooms = chatRoomRepository.findAllByProjectIdOrderByCreatedAtAsc(projectId);
        for (ChatRoomEntity room : rooms) {
            enqueueSystemMessage(
                projectId,
                room.getId(),
                sourceEventId,
                "PM_TRANSFERRED",
                newPmUserId == null ? "pm" : newPmUserId.toString(),
                body
            );
        }
    }

    private RoomSyncResult ensureOrUpdateTeamRoom(
        TeamEntity team,
        ChatRoomStatus desiredStatus,
        Instant now,
        UUID sourceEventId
    ) {
        ChatRoomEntity existing = chatRoomRepository.findByTeamId(team.getId()).orElse(null);
        if (existing == null) {
            UUID roomId = UUID.randomUUID();
            int inserted = jdbcTemplate.update(
                """
                INSERT INTO chat_rooms (id, project_id, team_id, room_type, name, status, created_at, updated_at)
                VALUES (?, ?, ?, 'TEAM', ?, ?, ?, ?)
                ON CONFLICT (team_id) WHERE team_id IS NOT NULL DO NOTHING
                """,
                roomId,
                team.getProjectId(),
                team.getId(),
                team.getName(),
                desiredStatus.name(),
                Timestamp.from(now),
                Timestamp.from(now)
            );
            ChatRoomEntity loaded = chatRoomRepository.findByTeamId(team.getId())
                .orElseThrow(() -> new IllegalStateException("Team chat room missing after insert for team=" + team.getId()));
            if (inserted > 0) {
                enqueueSystemMessage(
                    team.getProjectId(),
                    loaded.getId(),
                    sourceEventId,
                    "ROOM_CREATED",
                    "room",
                    "Team chat created for " + team.getName() + "."
                );
                return new RoomSyncResult(loaded.getId(), true);
            }
            existing = loaded;
        }

        boolean nameChanged = !team.getName().equals(existing.getName());
        boolean statusChanged = desiredStatus != existing.getStatus();
        if (nameChanged || statusChanged) {
            String previousName = existing.getName();
            ChatRoomStatus previousStatus = existing.getStatus();
            existing.setName(team.getName());
            existing.setStatus(desiredStatus);
            existing.setUpdatedAt(now);
            chatRoomRepository.saveAndFlush(existing);

            if (nameChanged) {
                enqueueSystemMessage(
                    team.getProjectId(),
                    existing.getId(),
                    sourceEventId,
                    "ROOM_RENAMED",
                    team.getName(),
                    "Team renamed from " + previousName + " to " + team.getName() + "."
                );
            }
            if (statusChanged && previousStatus == ChatRoomStatus.ACTIVE && desiredStatus == ChatRoomStatus.READ_ONLY) {
                enqueueSystemMessage(
                    team.getProjectId(),
                    existing.getId(),
                    sourceEventId,
                    "ROOM_ARCHIVED",
                    "archived",
                    "Team was archived. Chat is now read-only."
                );
            }
        }
        return new RoomSyncResult(existing.getId(), false);
    }

    private RoomSyncResult ensureLeadershipRoom(UUID projectId, Instant now, UUID sourceEventId) {
        ChatRoomEntity existing = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElse(null);
        if (existing != null) {
            return new RoomSyncResult(existing.getId(), false);
        }

        UUID roomId = UUID.randomUUID();
        int inserted = jdbcTemplate.update(
            """
            INSERT INTO chat_rooms (id, project_id, team_id, room_type, name, status, created_at, updated_at)
            VALUES (?, ?, NULL, 'LEADERSHIP', 'Leadership', 'ACTIVE', ?, ?)
            ON CONFLICT (project_id) WHERE room_type = 'LEADERSHIP' DO NOTHING
            """,
            roomId,
            projectId,
            Timestamp.from(now),
            Timestamp.from(now)
        );
        ChatRoomEntity loaded = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElseThrow(() -> new IllegalStateException("Leadership chat room missing after insert for project=" + projectId));
        if (inserted > 0) {
            enqueueSystemMessage(
                projectId,
                loaded.getId(),
                sourceEventId,
                "ROOM_CREATED",
                "leadership",
                "Leadership chat created."
            );
            return new RoomSyncResult(loaded.getId(), true);
        }
        return new RoomSyncResult(loaded.getId(), false);
    }

    private void reconcileMembersDiff(
        UUID projectId,
        UUID roomId,
        Set<UUID> desiredUserIds,
        Instant now,
        UUID sourceEventId,
        UUID skipJoinMsgUserIdOnRoomCreate
    ) {
        List<UUID> actualList = jdbcTemplate.queryForList(
            "SELECT user_id FROM chat_members WHERE room_id = ?",
            UUID.class,
            roomId
        );
        Set<UUID> actualUserIds = new LinkedHashSet<>(actualList);

        List<UUID> toAdd = desiredUserIds.stream()
            .filter(id -> !actualUserIds.contains(id))
            .sorted(UUID::compareTo)
            .toList();

        List<UUID> toRemove = actualUserIds.stream()
            .filter(id -> !desiredUserIds.contains(id))
            .sorted(UUID::compareTo)
            .toList();

        List<UUID> actuallyAdded = new ArrayList<>();
        for (UUID userId : toAdd) {
            int inserted = jdbcTemplate.update(
                """
                INSERT INTO chat_members (id, room_id, user_id, joined_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (room_id, user_id) DO NOTHING
                """,
                UUID.randomUUID(),
                roomId,
                userId,
                Timestamp.from(now)
            );
            if (inserted > 0) {
                actuallyAdded.add(userId);
                if (!userId.equals(skipJoinMsgUserIdOnRoomCreate)) {
                    String fullName = queryUserFullName(userId).orElse("A member");
                    enqueueSystemMessage(
                        projectId,
                        roomId,
                        sourceEventId,
                        "MEMBER_JOINED",
                        userId.toString(),
                        fullName + " joined the chat."
                    );
                }
            }
        }

        List<UUID> actuallyRemoved = new ArrayList<>();
        for (UUID userId : toRemove) {
            int deleted = jdbcTemplate.update(
                "DELETE FROM chat_members WHERE room_id = ? AND user_id = ?",
                roomId,
                userId
            );
            if (deleted > 0) {
                actuallyRemoved.add(userId);
                String fullName = queryUserFullName(userId).orElse("A member");
                enqueueSystemMessage(
                    projectId,
                    roomId,
                    sourceEventId,
                    "MEMBER_REMOVED",
                    userId.toString(),
                    fullName + " left the chat."
                );
            }
        }

        if (!actuallyAdded.isEmpty() || !actuallyRemoved.isEmpty()) {
            eventPublisher.publishEvent(new ChatRoomReconciledEvent(roomId, actuallyAdded, actuallyRemoved));
        }
    }

    private List<UUID> queryDesiredTeamMemberUserIds(UUID teamId, UUID projectId) {
        return jdbcTemplate.queryForList(
            """
            SELECT DISTINCT u.id
            FROM users u
            JOIN employees e ON e.user_id = u.id
            JOIN team_memberships tm ON tm.employee_id = e.id
            WHERE tm.team_id = ?
              AND tm.status = 'ACTIVE'
              AND e.status = 'ACTIVE'
              AND u.status = 'ACTIVE'
            UNION
            SELECT DISTINCT u.id
            FROM users u
            JOIN project_memberships pm ON pm.user_id = u.id
            WHERE pm.project_id = ?
              AND pm.role = 'PM'
              AND pm.status = 'ACTIVE'
              AND u.status = 'ACTIVE'
            """,
            UUID.class,
            teamId,
            projectId
        );
    }

    private List<UUID> queryDesiredLeadershipUserIds(UUID projectId) {
        return jdbcTemplate.queryForList(
            """
            SELECT DISTINCT u.id
            FROM users u
            JOIN employees e ON e.user_id = u.id
            JOIN team_memberships tm ON tm.employee_id = e.id
            JOIN teams t ON t.id = tm.team_id
            WHERE t.project_id = ?
              AND t.status = 'ACTIVE'
              AND tm.status = 'ACTIVE'
              AND tm.role = 'LEAD'
              AND e.status = 'ACTIVE'
              AND u.status = 'ACTIVE'
            UNION
            SELECT DISTINCT u.id
            FROM users u
            JOIN project_memberships pm ON pm.user_id = u.id
            WHERE pm.project_id = ?
              AND pm.role = 'PM'
              AND pm.status = 'ACTIVE'
              AND u.status = 'ACTIVE'
            """,
            UUID.class,
            projectId,
            projectId
        );
    }

    private Optional<UUID> queryActivePmUserId(UUID projectId) {
        List<UUID> ids = jdbcTemplate.queryForList(
            """
            SELECT pm.user_id
            FROM project_memberships pm
            JOIN users u ON u.id = pm.user_id
            WHERE pm.project_id = ?
              AND pm.role = 'PM'
              AND pm.status = 'ACTIVE'
              AND u.status = 'ACTIVE'
            ORDER BY pm.created_at ASC
            LIMIT 1
            """,
            UUID.class,
            projectId
        );
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.getFirst());
    }

    private Optional<String> queryUserFullName(UUID userId) {
        if (userId == null) {
            return Optional.empty();
        }
        List<String> names = jdbcTemplate.queryForList(
            "SELECT full_name FROM users WHERE id = ?",
            String.class,
            userId
        );
        return names.isEmpty() ? Optional.empty() : Optional.ofNullable(names.getFirst());
    }

    private Optional<String> queryEmployeeFullName(UUID employeeId) {
        if (employeeId == null) {
            return Optional.empty();
        }
        List<String> names = jdbcTemplate.queryForList(
            "SELECT full_name FROM employees WHERE id = ?",
            String.class,
            employeeId
        );
        return names.isEmpty() ? Optional.empty() : Optional.ofNullable(names.getFirst());
    }

    private boolean projectExists(UUID projectId) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM projects WHERE id = ?",
            Integer.class,
            projectId
        );
        return count != null && count > 0;
    }

    private void acquireAdvisoryLock(int namespace, UUID targetId) {
        jdbcTemplate.query(
            "SELECT pg_advisory_xact_lock(?, hashtext(?))",
            rs -> null,
            namespace,
            targetId.toString()
        );
    }

    private void enqueueSystemMessage(
        UUID projectId,
        UUID roomId,
        UUID sourceEventId,
        String systemEventType,
        String targetKey,
        String body
    ) {
        UUID messageId = sourceEventId != null
            ? UUID.nameUUIDFromBytes(
                (sourceEventId + ":" + roomId + ":" + systemEventType + ":" + targetKey)
                    .getBytes(StandardCharsets.UTF_8)
            )
            : UUID.randomUUID();

        outboxPublisher.enqueue(
            projectId,
            "CHAT_ROOM",
            roomId.toString(),
            roomId.toString(),
            OutboxEventType.CHAT_SYSTEM_MESSAGE,
            Map.of(
                "messageId", messageId.toString(),
                "roomId", roomId.toString(),
                "systemEventType", systemEventType,
                "body", body
            )
        );
    }

    private record RoomSyncResult(UUID roomId, boolean created) {}
}
