# MongoDB Schema & Index Guide

ProManage uses MongoDB 7 for high-volume chat history, per-room sequence counters, and per-user read cursors (`docs/SPEC.md` §2–§3). Postgres remains the system of record for users, projects, teams, `chat_rooms`, and `chat_members`.

## Authentication & Least Privilege

- **Compose root user** (`MONGO_INITDB_ROOT_USERNAME`) is used solely for container initialization (`deploy/mongo/init/01-init-app-user.js`) and container health pings.
- **Backend application user** (`promanage_app`) holds only `readWrite` on the target database (`promanage`). It cannot manage users or drop databases.

## Schema Migrations (`_mongo_migrations`)

Indexes are created idempotently at startup by `com.promanage.chat.MongoIndexInitializer` and tracked in `_mongo_migrations`:

| `_id` | Description |
| --- | --- |
| `001_chat_indexes` | Creates unique/query indexes on `messages` and `read_cursors`. |
| `002_github_indexes` | Creates unique/query indexes on `github_activity_events`. |
| `003_chat_search_indexes` | Creates text search index on `messages.body`, `{ roomId, deletedAt, seq }`, and `pending_attachments` indexes. |

Each migration is checked and applied on its own, so a database that already ran `001` still gets `002` on the next start.

## Collections

### 1. `messages`

Stores both `USER` messages and `SYSTEM` timeline events. Mutable sender profile fields are never trusted as authoritative; however, `senderSnapshotName` is always populated so historical messages remain readable if a member later leaves.

- `messageId` (`string`, UUID): external identifier. Deterministic UUID for `SYSTEM` messages emitted from `CHAT_SYSTEM_MESSAGE` outbox events.
- `clientMessageId` (`string?`, UUID): optional sender idempotency key for `USER` messages.
- `roomId` (`string`, UUID): references `chat_rooms.id` in Postgres.
- `seq` (`long`): monotonically increasing per-room sequence from `room_counters`.
- `senderType` (`string`): `USER` | `SYSTEM` | `GITHUB`.
- `senderUserId` (`string?`, UUID): Postgres `users.id` when `USER`; `null` when `SYSTEM` or `GITHUB`.
- `senderSnapshotName` (`string`): always written (`user.full_name`, `"System"`, or the linked employee name / GitHub login).
- `systemEventType` (`string?`): e.g. `ROOM_CREATED`, `MEMBER_JOINED`, `MEMBER_REMOVED`, `LEAD_CHANGED`, `PM_TRANSFERRED`, `ROOM_ARCHIVED`, `ROOM_RENAMED`.
- `body` (`string`): message content.
- `replyToMessageId` (`string?`): referenced `messageId` in the same room.
- `github` (`object?`, `GITHUB` messages only): `repoFullName`, `eventName`, `branch`, `tag`, `prNumber`, `prTitle`, `url`, `actorLogin`, `actorEmployeeId`, `actorName`, `occurredAt`, `deliveryId`. All values are sanitized; `url` is built from the repository full name, not from a payload link. `GITHUB` messages count toward unread counts.
- `attachments` (`array?`): `[{ attachmentId, objectKey, fileName, contentType, sizeBytes }]`. Never stores presigned URLs; short-lived download URLs are generated on read when `deletedAt == null`.
- `createdAt` (`ISODate`): creation timestamp (UTC).
- `editedAt` (`ISODate?`), `version` (`long`): edit timestamp and atomic concurrency counter.
- `deletedAt` (`ISODate?`), `deletedByUserId` (`string?`): soft-deletion tombstone state (`body` cleared to `""` and `attachments` cleared in DB; rendered as `"Message deleted"`).

**Indexes:**
1. `idx_messages_room_seq`: `{ roomId: 1, seq: -1 }` (`unique: true`) — primary backward pagination & forward reconnect catch-up.
2. `uq_messages_message_id`: `{ messageId: 1 }` (`unique: true`) — deduplicates `CHAT_SYSTEM_MESSAGE` retries and resolves `replyToMessageId`.
3. `uq_messages_client_msg_id`: `{ roomId: 1, senderUserId: 1, clientMessageId: 1 }` (`unique: true`, partial `{ clientMessageId: { $type: "string" } }`) — idempotent client send deduplication.
4. `idx_messages_room_created_at`: `{ roomId: 1, createdAt: -1 }` — time-range fallback.
5. `idx_messages_body_text`: text index on `body` — room-scoped full-text search.
6. `idx_messages_room_deleted_seq`: `{ roomId: 1, deletedAt: 1, seq: -1 }` — fast non-deleted message search & pagination.

### 2. `room_counters`

Atomic per-room sequence generator (`findAndModify` with `$inc: { seq: 1 }`, `upsert: true`, `returnNew: true`).

- `_id` (`string`, `roomId` UUID)
- `seq` (`long`)

### 3. `read_cursors`

Tracks each member's furthest-read position per room (`USER` and `READ_ONLY` rooms both permit cursor updates).

- `roomId` (`string`, UUID)
- `userId` (`string`, UUID)
- `lastReadMessageId` (`string`, UUID)
- `lastReadSeq` (`long`)
- `updatedAt` (`ISODate`)

**Indexes:**
1. `uq_read_cursors_room_user`: `{ roomId: 1, userId: 1 }` (`unique: true`)
2. `idx_read_cursors_user_id`: `{ userId: 1 }`

### 4. `github_activity_events`

Normalized GitHub events for the activity feed. One document per `(delivery, team)`, plus one document with `teamId: null` for repositories that are unmapped or whose mappings did not match. Documents are inserted idempotently with a deterministic `eventId` (`github:<deliveryId>[:<teamId>]`); a duplicate key means a retry already stored it.

- `eventId` (`string`): deterministic natural key.
- `projectId`, `connectionId`, `repositoryId`, `teamId` (`string?`, UUIDs): Postgres references as strings.
- `deliveryId` (`string`): GitHub delivery id.
- `githubRepoId` (`long?`), `repoFullName` (`string?`).
- `eventName` (`string`): `push` | `pull_request.opened` | `pull_request.closed` | `pull_request.merged` | `workflow_run.completed`.
- `actorLogin` (`string?`), `actorEmployeeId` (`string?`), `actorNameSnapshot` (`string?`).
- `branch`, `tag`, `prNumber`, `prTitle`, `url`, `commitCount`, `conclusion`, `workflowName`, `summaryText` (`string?`/`int?`): sanitized display data.
- `branchCreate`, `branchDelete`, `forcePush` (`boolean`).
- `status` (`string`): `DELIVERED` | `UNASSIGNED` | `SKIPPED_TEAM_ARCHIVED`.
- `occurredAt` (`ISODate`): event time (GitHub timestamp, else received time).
- `receivedAt` (`ISODate`): ingestion time, used by retention.

**Indexes:**
1. `uq_github_activity_event_id`: `{ eventId: 1 }` (`unique: true`) — idempotent insert.
2. `idx_github_activity_project_team_occurred`: `{ projectId: 1, teamId: 1, occurredAt: -1, eventId: -1 }` — team feed pages.
3. `idx_github_activity_project_actor`: `{ projectId: 1, actorLogin: 1 }` — actor filter.
4. `idx_github_activity_delivery_team`: `{ deliveryId: 1, teamId: 1 }` — delivery debugging.
5. `idx_github_activity_received_at`: `{ receivedAt: 1 }` — 90-day retention purge.
