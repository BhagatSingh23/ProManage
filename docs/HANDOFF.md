# ProManage Handoff

Last updated: 2026-12-10

## Current State
- **Completed:**
  - **Phase 1:** Monorepo, Compose (`postgres`, `redis`, `mongo`, `mailpit`, `backend`), Flyway `V1__baseline.sql`, Auth/JWT/Refresh rotation, Projects, Flutter shell & Auth.
  - **Phase 2 (a/b/c):** Employees, Teams, Hierarchy, PM transfer, Sharded Redis Streams outbox (`app.outbox.dispatcher=redis` / `postgres`), Flutter Employees/Teams/Hierarchy UI.
  - **Phase 3 (a/b/c):** Chat reconciler, MongoDB (`messages`, `read_cursors`, `room_counters`), Chat REST API, WebSocket `/ws/chat` (`POST /api/v1/ws/ticket`, Redis pub/sub fan-out, `AFTER_COMMIT` revocation + 30s revalidation backstop, limits), Flutter Chat UI & WS client.
- **Phase 4 (a-i, a-ii, b — complete):** GitHub connections, repositories, encrypted webhook secrets, public signed webhook ingestion (`POST /api/v1/github/webhooks/{connectionId}`), `github_deliveries` in Postgres (`@Transactional`), event routing & normalization, `GITHUB` chat messages, MongoDB `github_activity_events` feed, retention cleanup, Step A room discovery fixes, and Flutter GitHub Activity + PM Configuration UI.
- **Phase 5a (complete):** Backend Tasks (`V5__tasks_and_notifications.sql`, `V7__task_spec_statuses.sql`), SPEC statuses (`BACKLOG`, `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `BLOCKED`, `COMPLETED`), role matrix (`PM`, `LEAD`, `SENIOR`, `ENGINEER`), optimistic locking & archived-team `409`, GitHub PR link fields, split `TaskIT` (6 tests).
- **Phase 5b (complete):** Task notifications (`TASK_CREATED`, `TASK_ASSIGNED`, `TASK_STATUS_CHANGED`), PM-only Audit Viewer with recursive case-insensitive secret redaction, PM-only DLQ console (`AdminAuditAndOutboxDlqIT` split into 3 tests), atomic Lua `RedisLoginRateLimiter` with bounded in-process fallback (ADR 0010), and `ClientIpResolver` trusted-proxy validation.
- **Phase 5c (complete, awaiting review):** Flutter Tasks (Board + List across all 6 SPEC statuses, role-aware controls, `409` banners, Task Detail with GitHub PR metadata), Notifications (`30s` polling + app-resume refresh, `isSafeDeepLinkRoute`, read/unread filters & mark-read), Settings/Admin (User/Project settings, Audit filters & pagination, DLQ Retry confirmation, router-level PM guards). Verified `flutter analyze` (0 issues), `flutter test` (63/63), `flutter build macos`, 3× fresh-volume `integration_test/live_macos_phase5_test.dart`, bad-signature (`401`) live DB check (`0` rows stored), and full backend `mvn -B clean verify` (173/173 Redis, 173/173 with 8 `RedisOutboxIT` skipped Postgres). Nothing new committed; `phase-2`, `phase-3b`, `phase-3c`, `phase-4`, `phase-5a`, `phase-5b` tags updated locally.
- **Next:** Phase 6 (`docs/PHASE6-PLAN.md` awaiting approval: GitHub Actions CI, SPEC acceptance matrix, authorization matrix, security review, performance tests, remaining test splits).

## Verification Commands
- **Backend (Redis dispatcher):**
  `cd backend && TESTCONTAINERS_RYUK_DISABLED=true mvn -B clean verify -Dapi.version=1.44`
- **Backend (Postgres dispatcher):**
  `cd backend && TESTCONTAINERS_RYUK_DISABLED=true mvn -B clean verify -Dapi.version=1.44 -Dapp.outbox.dispatcher=postgres`
- **Flutter:**
  `cd app && flutter analyze && flutter test && flutter build macos`
- **Live Compose WebSocket:**
  `cd deploy && docker compose up -d --wait && python3 scripts/verify-live-ws.py && docker compose down -v`

## Platform Scope
- **Verified:** macOS desktop (`flutter test`, `flutter build macos`, `integration_test/live_macos_flow_test.dart`, `integration_test/live_macos_chat_test.dart`, `integration_test/live_macos_phase5_test.dart`).
- **Unverified:** Android (including OS background/doze WebSocket lifecycle), Windows, and Linux.

## Runbook Notes
- **Database Migrations Are Immutable After First Deployment:** Never modify any `backend/src/main/resources/db/migration/V*.sql` file once deployed; always add a new forward migration (`V{n+1}__*.sql`).
