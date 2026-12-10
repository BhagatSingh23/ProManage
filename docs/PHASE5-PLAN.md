# ProManage Phase 5 Plan: Tasks, Notifications, Settings & Admin Console

Status: **Proposed (Awaiting Approval)**  
Date: 2026-12-09

---

## 1. Current Application Assessment

### 1.1 Fully Implemented
- **Foundation & Auth (Phase 1):** Spring Boot 3.4.5, Flyway (`V1`–`V4`), Argon2id, JWT + 10s-grace refresh rotation, Mailpit email outbox, Actuator readiness (`db`, `redis`, `mongo`), Flutter Material 3 shell (`AppShell`, `GoRouter` auth guard, `InMemoryAccessTokenStore` + `SecureRefreshTokenStorage`, single-flight `AuthInterceptor`).
- **Employees, Teams & Hierarchy (Phase 2):** Employee directory/invite/leave, scoped teams & hierarchy (`404` for non-members), per-team roles (`PM`, `LEAD`, `SENIOR`, `ENGINEER`), atomic lead assignment & sole-lead guard, archived read-only teams, atomic PM transfer, sharded Redis Streams outbox (`app.outbox.dispatcher=redis` & `postgres` fallback), Flutter Employees/Teams/Hierarchy screens.
- **Real-time Chat (Phase 3):** State-based `ChatMembershipReconciler` + periodic sweep, MongoDB `messages` / `read_cursors` / `room_counters`, Chat REST API with `clientMessageId` dedupe & atomic Redis Lua rate limiting, WebSocket `/ws/chat` (`POST /api/v1/ws/ticket` `GETDEL`, 5s first-frame auth, Redis pub/sub fan-out, `room.added` post-commit discovery, `AFTER_COMMIT` revocation + 30s revalidation backstop, `knownRooms` & `latestSeqByRoom` heartbeats), Flutter Chat UI & WS client with `WidgetsBindingObserver` resume.
- **GitHub Integration (Phase 4):** Encrypted per-connection webhook secrets (`GithubSecretCipher` AES-256-GCM), public `POST /api/v1/github/webhooks/{connectionId}` with raw-body HMAC-SHA256 & uniform `401`, `github_deliveries` dedupe, handler registry (`push`, `pull_request.opened/closed/merged`, `workflow_run.completed`), glob/event/label routing, `GITHUB` chat messages, Mongo `github_activity_events` feed, 90/400-day retention, Flutter GitHub Activity & PM Configuration UI.

### 1.2 Partially Implemented / Missing
- **Tasks (`/tasks` placeholder):** No backend `tasks` module or Postgres tables; `/tasks` renders `ComingSoonScreen`.
- **Notifications (`/notifications` placeholder):** No in-app notification center, preferences, or unread notification badge; `/notifications` renders `ComingSoonScreen`.
- **Settings, Audit Viewer & Admin Jobs (`/settings` placeholder):** `audit_logs` is append-only in Postgres, and failed outbox rows land in `DEAD` + `promanage:outbox:dlq`, but there is no PM-only audit viewer, no DLQ/job replay endpoint, and no User/Project Settings UI.

### 1.3 UX, Backend, Security, Performance & Testing Gaps
- **UX / Workflows:** 3 of 9 sidebar destinations (`/tasks`, `/notifications`, `/settings`) are placeholders. Users cannot change their own password/profile preferences from Settings, and PMs cannot inspect `audit_logs` or replay `DEAD` outbox jobs without direct SQL/Redis access.
- **Backend / API:** `InMemoryLoginRateLimiter` is single-instance without key eviction; `GET /api/v1/chats` cold-cache unread count issues `O(rooms)` Mongo `count` queries; no `DEAD` outbox replay API (`SPEC.md` §12 #13).
- **Security / Permissions:** Password-reset request timing difference (`202` early return vs transactional outbox insert) noted in `PROGRESS.md`; DLQ replay must be strictly `PM`-only and audited.
- **Testing & Deployment:** Verified on **macOS** only (`Android`, `Windows`, `Linux` unverified); several Phase 2/3a/3b backend ITs bundle multiple assertions per method.

---

## 2. Next Logical Milestone & Prioritization

Phase 5 completes the remaining `docs/SPEC.md` MVP-late and operational features:
1. **Tasks (Core Team Workflow):** Depends on Projects, Teams, Employees, and GitHub (`github_activity_events` / PR links). High value for daily team coordination.
2. **In-App Notifications:** Depends on Tasks (assignments/status changes), Teams, and Chat/GitHub mentions/alerts.
3. **Admin Audit Viewer & Outbox/DLQ Replay Console + Debt Closures:** Directly closes `SPEC.md` §12 #13 (`DEAD` / `promanage:outbox:dlq` replay) and `InMemoryLoginRateLimiter` Redis migration.
4. **User & Project Settings:** Replaces the `/settings` placeholder with profile/password/theme settings and PM project settings + audit/jobs tabs.

---

## 3. Technical Debt to Address in Phase 5

1. **`DEAD` / DLQ Replay Endpoint (`SPEC.md` §12 #13):** Add PM-only `GET /api/v1/admin/outbox/dead` and `POST /api/v1/admin/outbox/{id}/retry` (plus `POST /api/v1/admin/outbox/retry-all` or batch), resetting `status = 'PENDING'`, `attempts = 0`, `next_attempt_at = now()`, `last_error = NULL` with an `audit_logs` entry.
2. **`InMemoryLoginRateLimiter` -> Redis:** Replace with a Redis Lua sliding-window/fixed-window limiter (matching `RedisChatRateLimiter`) so login rate limiting works across multiple backend instances with automatic TTL eviction.
3. **Cold-Cache `GET /api/v1/chats` Unread Cost (Optional/Targeted):** Documented `O(rooms)` Mongo count on cold cache; if time permits in 5b, keep indexed or batch via Mongo `$facet`/aggregation.

---

## 4. Phase 5 Architecture & Technical Plan

### 4.1 Database Changes (`V5__tasks_and_notifications.sql`)
- **`tasks`:** `id` (UUID PK), `project_id`, `team_id` (FK `teams`), `title` (VARCHAR 200), `description` (TEXT), `status` (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE`), `priority` (`LOW`, `MEDIUM`, `HIGH`, `URGENT`), `assignee_employee_id` (nullable FK `employees`), `created_by_user_id`, `github_pr_url` (nullable VARCHAR 500), `due_date` (nullable TIMESTAMPTZ), `created_at`, `updated_at`.
  - Indexes: `(team_id, status, updated_at DESC)`, `(assignee_employee_id, status)`, `(project_id)`.
- **`notifications`:** `id` (UUID PK), `user_id` (FK `users`), `project_id`, `kind` (`TASK_ASSIGNED`, `TASK_STATUS_CHANGED`, `TEAM_ROLE_CHANGED`, `GITHUB_ALERT`), `title`, `body`, `link_route` (e.g. `/tasks/{id}`), `read_at` (nullable TIMESTAMPTZ), `created_at`.
  - Indexes: `(user_id, read_at, created_at DESC)`.

### 4.2 Backend Changes
- **`com.promanage.task`:** `TaskEntity`, `TaskRepository`, `TaskService` (team-scoped CRUD, status transitions, assignee validation requiring active team membership, optional `github_pr_url` validation, outbox events `TASK_CREATED` / `TASK_ASSIGNED` / `TASK_STATUS_CHANGED`, audit logging), `TaskController` (`/api/v1/tasks`, `/api/v1/teams/{teamId}/tasks`).
- **`com.promanage.notification`:** `NotificationEntity`, `NotificationRepository`, `NotificationService` (outbox-driven creation, `GET /api/v1/notifications`, `PUT /api/v1/notifications/{id}/read`, `PUT /api/v1/notifications/read-all`, unread count).
- **`com.promanage.admin`:** `AdminAuditController` (`PM`-only `GET /api/v1/admin/audit-logs` with cursor/page & actor/action filters) and `AdminOutboxController` (`PM`-only `DEAD` list + retry endpoint).
- **Security & Authorization:**
  - Tasks: `PM` sees all project teams; `LEAD`/`SENIOR`/`ENGINEER` see/create/update tasks only in their active teams (`404` for non-members); archived teams reject task mutations with `409`.
  - Notifications: strictly scoped to `actor.userId()` (`404` for other users' notifications).
  - Audit & Outbox DLQ: strictly `PM`-only (`403` for non-PMs).

### 4.3 Flutter Changes
- **Tasks (`features/tasks/`):** `TaskApi`, `TasksController`, `TasksScreen` (team filter, status board/list, create/edit dialog, assignee picker, status transition chips, loading/empty/error states), `TaskDetailScreen`.
- **Notifications (`features/notifications/`):** `NotificationApi`, `NotificationsController`, `NotificationsScreen` (unread/all filter, mark-read, mark-all-read, deep-link tap to `/tasks/:id` or `/chats/:id`).
- **Settings, Audit & Jobs (`features/settings/`):** `SettingsScreen` with User Settings (theme, password change/profile), and PM-only tabs for Project Settings, Audit Log Viewer, and Outbox DLQ Console (with Retry button).
- **Router (`app_router.dart`):** Replace `/tasks`, `/notifications`, `/settings` placeholders.

### 4.4 Risks & Dependencies
- **Task-to-team membership:** Assigning a task to an employee who is not an active member of `team_id` must return `400`/`409`; removing a member from a team should leave historical tasks intact (or unassign).
- **DLQ retry idempotency:** Retrying a `DEAD` outbox row must respect `processed_events` / deterministic IDs so re-running a partially succeeded handler never duplicates side effects.

---

## 5. Independently Reviewable Checkpoints

### Checkpoint 5a: Backend Tasks (`V5__tasks_and_notifications.sql` + Task API)
- **Scope:** Flyway `V5` (`tasks` + `notifications` tables), `com.promanage.task` entities, repository, service, controller, outbox events, audit entries, and `TaskIT` integration tests.
- **Exclusions:** No notifications consumer, no DLQ/audit endpoints, no Flutter UI.
- **Acceptance Criteria:** Team-scoped task CRUD, status transitions, active-member assignee check, archived-team `409`, `404` for non-members, `audit_logs` + `outbox_events` written.
- **Required Tests:** `TaskIT` (CRUD, permissions, non-member `404`, invalid assignee `400`/`409`, archived team `409`, audit & outbox rows); full `mvn -B clean verify` on both `redis` and `postgres` dispatchers.
- **Stop Point:** Pause for review with raw `mvn -B clean verify` output.

### Checkpoint 5b: Backend Notifications, Audit/DLQ Console & Debt Closures
- **Scope:** `com.promanage.notification` (outbox handler for `TASK_ASSIGNED` / `TASK_STATUS_CHANGED`, REST endpoints), `com.promanage.admin` (`PM`-only `audit-logs` & `outbox/dead` + `retry`), `RedisLoginRateLimiter` replacing `InMemoryLoginRateLimiter`, updated `docs/openapi.json` & ADR `0010`.
- **Exclusions:** No Flutter UI.
- **Acceptance Criteria:** Notifications created idempotently from outbox, `DEAD` outbox row listed and retried via API (`SPEC.md` §12 #13), login rate limiter backed by Redis.
- **Required Tests:** `NotificationIT`, `AdminAuditAndOutboxDlqIT` (failing handler -> `DEAD` -> `GET /admin/outbox/dead` -> fault fixed -> `POST /admin/outbox/{id}/retry` -> `DONE`), `AuthLifecycleIT`; full `mvn -B clean verify` on both dispatchers.
- **Stop Point:** Pause for review with raw `mvn -B clean verify` output.

### Checkpoint 5c: Flutter Tasks, Notifications & Settings/Admin UI + Live Verification
- **Scope:** Flutter `features/tasks/`, `features/notifications/`, `features/settings/` (User Settings + PM Audit Viewer & DLQ Retry Console), `app_router.dart` wiring, unit/widget tests, `live_macos_phase5_test.dart`, `docs/PROGRESS.md`, `docs/HANDOFF.md`.
- **Exclusions:** No Android/Windows/Linux builds (documented as unverified).
- **Acceptance Criteria:** All 9 sidebar destinations functional (zero `ComingSoonScreen` placeholders left), loading/empty/error/success states on all new screens, PM-gated Audit & DLQ tabs.
- **Required Tests:** `flutter analyze`, `flutter test`, `flutter build macos`, and live macOS integration test against fresh Docker Compose stack.
- **Stop Point:** Final Phase 5 review.
