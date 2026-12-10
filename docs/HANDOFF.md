# ProManage Handoff

Last updated: 2026-12-09

## Current State
- **Completed:**
  - **Phase 1:** Monorepo, Compose (`postgres`, `redis`, `mongo`, `mailpit`, `backend`), Flyway `V1__baseline.sql`, Auth/JWT/Refresh rotation, Projects, Flutter shell & Auth.
  - **Phase 2 (a/b/c):** Employees, Teams, Hierarchy, PM transfer, Sharded Redis Streams outbox (`app.outbox.dispatcher=redis` / `postgres`), Flutter Employees/Teams/Hierarchy UI.
  - **Phase 3 (a/b/c):** Chat reconciler, MongoDB (`messages`, `read_cursors`, `room_counters`), Chat REST API, WebSocket `/ws/chat` (`POST /api/v1/ws/ticket`, Redis pub/sub fan-out, `AFTER_COMMIT` revocation + 30s revalidation backstop, limits), Flutter Chat UI & WS client.
- **Phase 4a-i (approved):** GitHub connections, repositories, encrypted webhook secrets, public signed webhook ingestion, dedupe ledger, durable delivery storage, `ping` health path, recovery sweeper. See ADR 0007 and `docs/github-webhooks.md`.
- **Phase 4a-ii (complete, awaiting review):** event routing and handlers (push, `pull_request.opened/closed/merged`, `workflow_run.completed`), repository-to-team mapping API with event/branch/label filters, `GITHUB` chat messages with deterministic ids, MongoDB activity feed with PM/member scoping and cursors, 90/400-day retention, and recovery of 4a-i `RECEIVED` deliveries whose outbox event is `DONE`. See ADR 0008, `docs/github-webhooks.md` and `docs/mongo.md`.
- **Phase 4b (complete, awaiting review):** Step A room discovery fixes (post-commit `room.added` control event, `knownRooms` in heartbeats/pong capped at 100, `room.sync` capped at 20 rooms per frame, client chunked batch sync + throttled refetch, manual refresh removed) and the Flutter GitHub UI (activity feed with team/event/PM `UNASSIGNED` filters, PM-only configuration for connections/repositories/mappings, secret-shown-once dialog, `GITHUB` chat bubble with copy-link). See ADR 0009. Verified `flutter analyze`, `flutter test` (52/52), `flutter build macos`, backend `Chat*` suites (35 tests). Nothing is committed; the user handles Git.
- **Next:** Phase 5 (tasks, notifications, settings/audit/jobs).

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
- **Verified:** macOS desktop (`flutter test`, `flutter build macos`, `integration_test/live_macos_flow_test.dart`, `integration_test/live_macos_chat_test.dart`).
- **Unverified:** Android (including OS background/doze WebSocket lifecycle), Windows, and Linux.
