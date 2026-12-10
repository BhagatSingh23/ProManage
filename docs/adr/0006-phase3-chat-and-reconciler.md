# ADR 0006: Phase 3 Chat Storage, State-Based Reconciler & Outbox Fan-Out

- **Status:** Accepted
- **Date:** 2026-12-09
- **Phase:** Phase 3 (3a-i Infra & Reconciler; 3a-ii/3b/3c to build on this foundation)

## Context

Phase 3 introduces team chat rooms, a project-wide leadership chat, persisted message history, read cursors, and real-time messaging (`docs/SPEC.md` §2, §3, §5). Per ADR `0004`, Redis Streams outbox delivery is best-effort per partition under retry overtaking, so chat membership reconciliation cannot rely on incremental event ordering.

## Decisions

1. **Postgres vs. MongoDB Ownership Boundaries:**
   - **Postgres (`V3__chat.sql`):** Owns `chat_rooms` (`TEAM`, `LEADERSHIP`; `ACTIVE`, `READ_ONLY`) and `chat_members` (`uq_chat_members_room_user`), enforcing transactional integrity and authorization checks alongside `users`, `teams`, `team_memberships`, and `project_memberships`.
   - **MongoDB 7 (`docs/mongo.md`):** Owns `messages`, `room_counters` (atomic per-room monotonic `seq`), `read_cursors`, and `_mongo_migrations`.
   - **Sender Snapshot & Read Hydration:** `messages.senderSnapshotName` is always written (even for live `USER` messages, and `"System"` for `SYSTEM` messages) so history remains intelligible after a user leaves.
   - **Least-Privilege Mongo App User:** Compose (`deploy/mongo/init/01-init-app-user.js`) and `IntegrationTestSupport` create a dedicated `promanage_app` user holding only `readWrite` on the target database, reserving root credentials solely for init/container health pings.

2. **State-Based Reconciler & Triggers:**
   - `ChatReconcilerService` recomputes desired `user_id`s directly from Postgres using `status = 'ACTIVE'` across `team_memberships`, `teams`, `employees`, `users`, and `project_memberships`, and diffs them idempotently against `chat_members` under per-room Postgres transaction advisory locks (`pg_advisory_xact_lock`).
   - Triggers: outbox events (`PROJECT_CREATED`, `USER_ACTIVATED`, `USER_SUSPENDED`, `USER_REACTIVATED`, `EMPLOYEE_LEFT`, `TEAM_CREATED`, `TEAM_RENAMED`, `TEAM_ARCHIVED`, `TEAM_MEMBER_ADDED`, `TEAM_MEMBER_ROLE_CHANGED`, `TEAM_MEMBER_REMOVED`, `TEAM_MEMBER_TRANSFERRED`, `TEAM_LEAD_CHANGED`, `PM_TRANSFERRED`) plus a periodic `@Scheduled` safety sweep (`ChatReconcilerScheduler`).
   - `PROJECT_CREATED` initializes the `LEADERSHIP` room immediately (with the PM alone when default teams are lead-less).

3. **Archived-Team Lead Rule:**
   - Archiving a team (`teams.status = 'ARCHIVED'`) transitions its `TEAM` chat room to `status = 'READ_ONLY'`; existing active team members and the PM retain read access in `chat_members` to view history, while new message/typing mutations are rejected (`409 Conflict`).
   - In the `LEADERSHIP` room, only `LEAD` memberships on `ACTIVE` teams (`teams.status = 'ACTIVE'`) grant leadership chat membership alongside the active `PM`. Consequently, archiving a team removes that team's lead from the `LEADERSHIP` room unless they still hold an active `LEAD` role on at least one other `ACTIVE` team (or are the `PM`).

4. **Multi-Handler Outbox Dispatch & System Messages:**
   - `OutboxHandlerExecutor` (used by both `PostgresOutboxDispatcher` and `RedisStreamConsumer`) dispatches each event to **all** matching `OutboxEventHandler` beans, recording `processed_events` idempotency keyed by `(event_id, handler.consumerGroup())` where `consumerGroup()` defaults to the handler class name.
   - Reconciler system messages are emitted inside the Postgres reconciliation transaction as `OutboxEventType.CHAT_SYSTEM_MESSAGE` events carrying a deterministic `messageId` derived from `(sourceEventId, roomId, systemEventType, targetKey)`, then persisted idempotently to MongoDB `messages` by `ChatSystemMessageOutboxHandler`.

5. **Actuator Readiness:**
   - `/actuator/health/readiness` now checks `db,redis,mongo` while Compose `backend` container `healthcheck` stays on `/actuator/health/liveness`.

## Consequences & Revisit Triggers

- Every backend change that alters `chat_rooms` or `chat_members` remains ACID-consistent with domain tables and safe under concurrent reconciler runs or duplicate outbox deliveries.
- **3a-ii REST Semantics:**
  - Every `/api/v1/chats/{roomId}*` endpoint checks Postgres `chat_members` (cached in Redis with post-commit eviction on reconciler changes) and returns `404` for non-members.
  - Per-room `seq` comes atomically from Mongo `room_counters`; duplicate `(roomId, senderUserId, clientMessageId)` retries return `200 OK` with the original message without advancing `seq`.
  - Unread counts exclude `SYSTEM` messages and the caller's own `USER` messages, are cached in Redis per `(userId, roomId)` with full recomputation from Mongo `read_cursors` + `messages` on cache miss or Redis flush, and read-cursor updates move strictly forward even in `READ_ONLY` archived rooms.
  - Cross-room `replyToMessageId` values are rejected (`400 Bad Request`), body length (`4000`), page size (`max 100`), and per-user Redis-backed message rate limiting (`429 Too Many Requests`) are enforced, and archived (`READ_ONLY`) rooms reject new sends with `409 Conflict`.
- **Revisit triggers:** `3c` adds Flutter chat UI & WS reconnect gap detection; `3d` adds `[MVP-late]` message edit/delete/search.
- **3b WebSocket Protocol & Safety Semantics:**
  - Auth uses a short-lived (30s TTL) single-use ticket (`POST /api/v1/ws/ticket`) passed in the first WebSocket JSON frame (`{ type: "auth", payload: { ticket } }` within 5s) rather than URL query parameters so tickets never enter HTTP access logs, consumed atomically via Redis `GETDEL`.
  - All messages use JSON envelopes `{ type, id, ts, payload }`; every `room.sync`, `message.send`, `typing.*`, and `read.update` verifies Postgres `users.status = 'ACTIVE'` and `chat_members` directly.
  - Because concurrent duplicate `clientMessageId` insert races can allocate sequence holes in Mongo `room_counters`, `room.synced` reports `syncedUpToSeq`; clients treat `seq <= syncedUpToSeq` holes as permanent and trigger catch-up sync only for gaps above `lastContiguousSeq`.
  - Membership removals/suspensions publish `AFTER_COMMIT` Redis Pub/Sub control events (`ACCESS_REVOKED`, `USER_SUSPENDED`), backed by a 30s scheduled per-session Postgres revalidation backstop in case a control event is dropped.
  - Enforced server limits: max frame size (`64 KB`), per-user concurrent session cap (`5`), outbound send-buffer/time slow-consumer termination (`ConcurrentWebSocketSessionDecorator`), idle timeout (`120s`), and periodic `latestSeq` heartbeats (`25s`).
