# ProManage Progress

Last updated: 2026-12-10

## Phase 1: Foundation (Complete)

### Done
- **Monorepo & Compose infrastructure (`deploy/`):**
  - Created `/backend`, `/app`, `/deploy`, `/docs/adr`.
  - Added `deploy/.env.example`, `deploy/postgres/init/01-init-roles.sh`, multi-stage `backend/Dockerfile` (non-root `promanage` user with read-only app permissions), and `deploy/docker-compose.yml` with pinned images (`postgres:16.13-alpine`, `mongo:7.0.48`, `redis:7.4.9-alpine`, `axllent/mailpit:v1.21.8`, `backend`), `127.0.0.1` port bindings, Redis & Mongo authentication, and healthy-based `depends_on`.
  - Verified live Compose stack on fresh volumes (`docker compose ps`, `/actuator/health/readiness`, backend E2E, and live macOS Flutter app flow).
- **Backend skeleton & security (`backend/`):**
  - Spring Boot `3.4.5` + Java 21, `CorrelationIdFilter`, structured JSON logging (`logstash-logback-encoder`), centralized RFC 7807 `GlobalExceptionHandler`.
  - Restricted Actuator (`/actuator/health/readiness` checking Postgres `db` only; non-health actuator endpoints require `PM`), OpenAPI/Swagger UI enabled in `dev` profile only.
  - HS256 JWT secret validation (`>= 32` bytes enforced at startup outside `dev`).
- **Database schema, audit & outbox:**
  - Flyway `V1__baseline.sql` creating `users`, `projects`, `employees`, `project_memberships`, `refresh_tokens`, `audit_logs`, `outbox_events`.
  - Separate DB roles (`promanage_migrator` for Flyway/DDL, `promanage_app` for runtime DML); `audit_logs` FKs use `ON DELETE RESTRICT` (no `SET NULL`), `promanage_app` has `SELECT, INSERT` only, and a trigger enforces append-only immutability.
  - `OutboxPublisher` / `OutboxDispatcher` interfaces with `PostgresOutboxDispatcher` (`FOR UPDATE SKIP LOCKED`, exponential backoff + jitter, `DEAD` transition, stale `PROCESSING` lock reclaim).
- **Auth, user lifecycle & projects:**
  - Env-seeded initial PM (`BOOTSTRAP_PM_EMAIL`, email-only, `PENDING_ACTIVATION` + outbox email).
  - Argon2id password hashing, login with uniform `401` errors and sliding-window rate limiting (`429` + `Retry-After`), per-request Postgres user-status check.
  - Refresh rotation with 10s grace window (no family revocation inside grace window; full family revocation outside grace window).
  - Single-use activation and password-reset tokens generated at send time in `UserEmailOutboxHandler` (`userId`-only outbox payload); reset confirmation and suspension revoke all refresh tokens.
  - `POST /api/v1/projects` (PM-only, caller becomes PM, creates PM's `employees` row, `409` if project exists) and `POST /api/v1/users/invite` (PM-only, `EMPLOYEE`-only, `409` until a project exists).
- **Flutter shell & auth flow (`/app`, Flutter `3.50.1` / Dart `3.14.0`):**
  - Scaffolded `android`, `macos`, `linux`, and `windows` targets via `flutter create`.
  - Material 3 light & dark themes (`AppTheme`, `themeModeProvider`).
  - `InMemoryAccessTokenStore` (access token in memory only) + `SecureRefreshTokenStorage` (`flutter_secure_storage` for refresh token only).
  - `AppConfig.resolveBaseUrl` (`API_BASE_URL` `--dart-define`, defaulting to `http://10.0.2.2:8080` on Android and `http://127.0.0.1:8080` on desktop).
  - `AuthInterceptor` with single-flight refresh lock (sharing one `/api/v1/auth/refresh` call across parallel 401s).
  - `GoRouter` auth guard (`/login`, `/activate`, `/reset-password`, `/splash`, protected `ShellRoute` routes) and responsive `AppShell` (desktop persistent sidebar + Android bottom navigation & drawer) with all 9 sidebar destinations reachable.
  - Screens: Login, Activation, Password Reset, Dashboard, Projects (including PM project creation), and Phase placeholders.
  - Verified `flutter analyze` (0 issues), `flutter test` (10/10 passed), `flutter build macos` (`Release/promanage_app.app`), and live macOS integration test (`integration_test/live_macos_flow_test.dart` against Compose on `127.0.0.1:8080`).
  - **Platform verification scope:** Verified on **macOS** only; **Android**, **Windows**, and **Linux** builds/runs were scaffolded but **not verified** in Phase 1.
- **ADRs:**
  - `docs/adr/0001-phase1-foundation-decisions.md`
  - `docs/adr/0002-defer-minio-from-phase1-compose.md`

### In Progress / Next
- **Phase 2a (Complete — Backend Teams, Employees & PM Transfer on Postgres Outbox):**
  - Flyway `V2__teams_and_outbox_redis.sql`: `employees.department`, `employees.github_username`, `UNINVITED` status, `teams`, `team_memberships` (with partial unique indexes `uq_team_active_member`, `uq_team_active_lead`, `uq_team_active_pm`), `outbox_events.seq` + `PUBLISHED` status, and `processed_events`.
  - Employee directory & lifecycle (`GET /api/v1/employees`, `/employees/me`, `/employees/{id}`, `POST /employees`, `PATCH /employees/{id}`, `POST /employees/{id}/invite`, `POST /employees/{id}/leave`, `/users/invite` wrapper).
  - Teams, per-team roles (`PM`, `LEAD`, `SENIOR`, `ENGINEER`), scoped `/teams` & `/hierarchy` (`404` for non-members), `PUT /teams/{id}/lead` (`previousLeadRole` = `SENIOR`/`ENGINEER`/`REMOVE`, auto-add, row lock, lead-less teams), sole-lead removal guard, atomic `POST /teams/transfer-member`, archive (`ARCHIVED` read-only, no unarchive), unique violations mapped to `409`.
  - Atomic `POST /api/v1/projects/current/transfer-pm` and per-request Postgres role/status check in `JwtAuthenticationFilter`.
  - Defined all Phase 2 membership/team/PM-transfer outbox event types with `Phase1DomainOutboxHandler`.
- **Phase 2b (Complete — Sharded Redis Streams Outbox):**
  - Added `spring-boot-starter-data-redis`, `RedisOutboxTopology`, `RedisOutboxRelay`, `RedisStreamConsumer`, `PublishedOutboxSweeper`, `ProcessedEventsCleanupJob`, and `RedisOutboxDispatcher` behind `app.outbox.dispatcher=redis` (with `PostgresOutboxDispatcher` selectable via `app.outbox.dispatcher=postgres`).
  - Enforced strict per-partition `seq` ordering across concurrent relays, single active consumer per shard via Redis lease, `XAUTOCLAIM` only after lease expiry, idempotent `processed_events` consumption, backoff retries -> DLQ (`promanage:outbox:dlq`) + Postgres `DEAD`, stale `PUBLISHED` sweep, `processed_events` retention cleanup, Redis AOF in Compose, and `db,redis` in `/actuator/health/readiness`.
  - Verified full suite (`60/60`) under `redis` dispatcher and all non-Redis tests (`53/53`, `7` Redis-specific skipped) under `postgres` dispatcher.
- **Phase 2c (Complete — Flutter Employees, Teams, Hierarchy & PM Transfer UI):**
  - Implemented `EmployeeApi` / `EmployeeDirectory` / `EmployeeDetail` (PM-only directory with search & status filter, unlinked `UNINVITED` employee creation, single-step & separate invite, `PATCH` editing, suspension/reactivation, leave workflow, and non-PM self-profile view via `/api/v1/employees/me`).
  - Implemented `TeamApi` / `TeamsScreen` / `TeamDetailScreen` / `HierarchyScreen` (scoped teams list, `includeArchived`, team creation with optional lead, permission-aware actions for `PM`, `LEAD`, `SENIOR`, `ENGINEER`, lead assignment with `previousLeadRole` = `SENIOR`/`ENGINEER`/`REMOVE`, sole-lead removal guard with replacement picker, 404 handling for non-members, 409 error banners, and PM transfer in Hierarchy).
  - Updated `app/android/app/src/debug/AndroidManifest.xml` so `android:usesCleartextTraffic="true"` is debug-only, and added `docs/adr/0005-flutter-macos-keychain-and-cleartext.md`.
  - Verified `flutter analyze` (0 issues), `flutter test` (17/17 passed), `flutter build macos` (`Release/promanage_app.app`), and live macOS integration test (`integration_test/live_macos_flow_test.dart` against Compose).
  - **Platform verification scope:** Verified on **macOS** only; **Android**, **Windows**, and **Linux** builds/runs were **not verified** in Phase 2.
- **Phase 3a & 3b (Complete — Backend Chat Reconciler, MongoDB, REST & WebSocket Real-time):**
  - Flyway `V3__chat_rooms_and_members.sql` (`chat_rooms`, `chat_members`), MongoDB `messages`, `read_cursors`, `room_counters`, least-privilege Mongo user, and `db,redis,mongo` in `/actuator/health/readiness`.
  - State-based idempotent `ChatMembershipReconciler` + deterministic `CHAT_SYSTEM_MESSAGE` outbox handler + periodic safety sweep.
  - Chat REST API (`GET /api/v1/chats`, `GET /api/v1/chats/{roomId}/messages`, `POST /api/v1/chats/{roomId}/messages` with `clientMessageId` dedupe & atomic Redis Lua rate limiting, `PUT /api/v1/chats/{roomId}/read`).
  - WebSocket `/ws/chat` with `POST /api/v1/ws/ticket` (`GETDEL`, 30s TTL), 5s first-frame auth, Redis pub/sub fan-out, `AFTER_COMMIT` `ACCESS_REVOKED`/`USER_SUSPENDED` control path + 30s Postgres revalidation backstop, `latestSeq` heartbeats, `syncedUpToSeq` gap handling, and frame/session/buffer/idle limits.
- **Phase 3c (Complete — Flutter Chat):**
  - Implemented `ChatModels`, `ChatApi` (using refreshing `dioProvider` for `/api/v1/ws/ticket` and REST), `ChatWsClient` (fresh ticket per connect, exponential backoff with jitter capped at `30s`, no retry after `401`/`4401`/`4403`/`access.revoked`, `WidgetsBindingObserver` app-lifecycle resume), `ChatController` (`mergeAndSortMessages` deduping by `messageId` & sorting strictly by `seq`, `shouldSyncForGap` treating holes `<= syncedUpToSeq` as permanent, optimistic reconciliation & retry reusing `clientMessageId`, visible-only non-backward read marking, logout socket disconnect), `ChatsScreen`, and `ChatRoomScreen`.
  - Verified `flutter analyze` (0 issues), `flutter test` (28/28 passed), `flutter build macos`, and 3× fresh-volume live macOS integration test runs (`integration_test/live_macos_chat_test.dart`).
  - **Platform verification scope:** Verified on **macOS** only; **Android**, **Windows**, and **Linux** builds/runs were **not verified** in Phase 3.
- **Phase 4a-i (Complete — GitHub connections, webhook ingestion, signatures, dedupe, durable storage):**
  - Flyway `V4__github.sql`: `github_connections` (encrypted secret + key version + `notify_unassigned_repo_events`), `github_repositories`, `repository_team_mappings`, `github_deliveries` (unique `(connection_id, delivery_id)`, nullable payload, `outbox_event_id`), `github_delivery_team_status`.
  - `GithubSecretCipher` (AES-256-GCM, nonce||ciphertext||tag, connection id as AAD, key version) and `GithubSecretKeyValidator` (startup failure outside dev when `APP_GITHUB_SECRET_ENCRYPTION_KEY` is missing; malformed key fails in every profile). Dev/test keys live in `application-dev.yml` / `application-test.yml` and Compose.
  - PM-only connection and repository API (`/api/v1/github/connections*`, `/api/v1/github/repositories/{id}`), secret returned only by create and rotate, rotation invalidates the old secret immediately, audit entries for every management action, connection delete guarded by repositories and deliveries (`409`).
  - Public `POST /api/v1/github/webhooks/{connectionId}`: Redis rate limit per connection and IP (unknown ids included) → bounded body read (`413`, chunk-safe) → content type (`415`) → connection lookup → HMAC-SHA256 over the raw body (`401`, uniform for unknown/disabled/bad/missing signature) → header/JSON validation (`400`) → atomic `github_deliveries` + `GITHUB_DELIVERY_RECEIVED` outbox write (`202`).
  - The 4a-i routing handler marked `ping` as `IGNORED` and kept other events `RECEIVED`; 4a-ii replaced it with `GithubRoutingOutboxHandler`. `GithubIngestSweeper`/`GithubIngestRecoveryService` re-enqueue `RECEIVED` deliveries with no outbox row after the stale timeout.
  - Tests: `GithubWebhookIngestIT` (20), `GithubSecretCipherTest` (4), `GithubSecretKeyValidatorTest` (4), `GithubWebhookBodyReaderTest` (3). Full backend suite: 125 tests, 0 skipped on the Redis dispatcher; 125 tests with the 8 `RedisOutboxIT` cases skipped on the Postgres dispatcher.
  - Docs: `docs/github-webhooks.md` (setup, ngrok/cloudflared, signed curl, responses, rotation, troubleshooting), `docs/adr/0007-github-webhook-ingestion.md`, `docs/openapi.json`.
  - **Phase 4a-i boundary:** no routing, no chat delivery, no activity feed, no Flutter UI. Stored events stay `RECEIVED` until 4a-ii. No payload/event purge job yet; the 400-day dedupe boundary is documented (after it expires, a replay may be accepted).
- **Phase 4a-ii (Complete — GitHub routing, normalization, `GITHUB` chat delivery, activity feed, retention, legacy recovery):**
  - Event handlers: `GithubPushHandler`, `GithubPullRequestHandler` (`opened`/`closed`/`merged`), `GithubWorkflowRunHandler` (`completed`) behind `GithubEventHandlerRegistry`; new event types are added as beans. Text is sanitized (control characters removed, title 300 / ref 200 / summary 4000), URLs are built from the repository full name, never from payload `html_url`.
  - Routing: `GithubRoutingOutboxHandler` (`GITHUB_DELIVERY_RECEIVED`) → `GithubRoutingService` writes one `github_delivery_team_status` row and one `GITHUB_TEAM_DELIVERY` outbox event per matched team in one transaction. Filters: event-type allow-list AND branch glob (`*`, `**`, `?`, no regex) AND labels (PR only, case-insensitive). No match → `UNASSIGNED` with a feed item only; unsupported event/action → `IGNORED`; archived team → `SKIPPED_TEAM_ARCHIVED` with a feed item and no chat.
  - Team delivery: `GithubTeamDeliveryOutboxHandler` → deterministic message id `UUID.nameUUIDFromBytes("github:" + deliveryId + ":" + teamId)`, lookup-before-sequence, `senderType=GITHUB` with sanitized metadata, unread cache invalidation and `message.new` publish. Retries after `DELIVERED`/`DEAD`/`SKIPPED` are no-ops. Failed attempts are recorded in a `REQUIRES_NEW` recorder so `FAILED`/`DEAD` survives the handler rollback; one team's failure does not affect another.
  - Feed: MongoDB `github_activity_events` (one document per delivery+team, plus one `teamId: null` for unmapped), deterministic `eventId`, migration `002_github_indexes`. `GET /api/v1/github/feed` with `teamId`/`repositoryId`/`eventType`/`actor`/`limit`/`before` and PM-only `scope=unassigned`; PM sees all, members see their active teams, foreign team → `404`, non-PM `scope=unassigned` → `403`, invalid cursor/limit → `400`.
  - Mapping API (PM only, audited): `GET/PUT/DELETE /api/v1/github/repositories/{id}/mappings[/{teamId}]`, with event-type, glob, label and size validation.
  - Recovery: the sweep now re-enqueues `RECEIVED` deliveries whose outbox event is `DONE`, which routes everything ingested during 4a-i. Handlers always end in a terminal delivery status, so the sweep cannot loop.
  - Retention: payload nulled at 90 days only for deliveries that finished routing, feed documents purged at 90 days, dedupe rows at 400 days; hourly cleanup (`APP_GITHUB_RETENTION_CLEANUP_INTERVAL`).
  - Tests: `GithubRoutingIT` (17, includes the concurrent deterministic-message-id race and a disabled-connection mid-flight delivery), `GithubRetentionIT` (1), `GithubGlobMatcherTest` (4), `GithubEventHandlerTest` (6); `GithubWebhookIngestIT` updated for the new `UNASSIGNED` outcome (20).
  - Docs: `docs/github-webhooks.md` (mapping, feed, retention, legacy recovery), `docs/mongo.md` (`002_github_indexes`, `github_activity_events`, `GITHUB` messages), `docs/adr/0008-github-routing-chat-and-feed.md`, `docs/openapi.json`.
  - **Phase 4a-ii boundary:** no Flutter GitHub UI, no Step A fixes, no live GitHub delivery test (signed MockMvc deliveries only).
- **Phase 4b (Complete — Step A room discovery + Flutter GitHub UI):**
  - Step A backend: `ChatControlEvent.ROOM_ADDED` published post-commit by `ChatCacheService` when the reconciler adds a member; `ChatWebSocketSessionRegistry` handles it for every authenticated session (even one with no subscriptions yet) and sends `room.added`; heartbeats and `pong` now carry `knownRooms` (capped at 100); `room.sync` is capped at 20 rooms per frame and returns `400 INVALID_PAYLOAD` above that.
  - Step A Flutter: on `auth.ok` the controller loads rooms and syncs all of them in chunks of 20 (`afterSeq = latestSeq`); `room.added` refetches the list and syncs the new room; an unknown room in a heartbeat triggers one refetch throttled to 30 s; the "Refresh chats" action was removed.
  - GitHub UI: `GithubApi`/`DioGithubApi` client layer, `GithubFeedController` (team/event/scope filters, cursor pagination), `GithubConnectionsNotifier` (create/rotate/status/delete), repository and mapping providers, `GithubScreen` with an Activity tab for everyone and a PM-only Configuration tab, secret-shown-once dialog, repository registration dialog, and a mapping editor with client-side glob/label validation.
  - Chat: `ChatGithubMetadata` on `ChatMessage` and a dedicated `GITHUB` bubble that renders the plain-text body with repository, event, actor, branch/tag and PR metadata, plus copy-to-clipboard for `https://github.com/...` links (no URL launcher dependency exists).
  - Tests: split the bundled multi-behaviour chat test into six focused tests; added Step A tests (batch sync of 25 rooms as 20+5, `room.added` refetch + sync, throttled heartbeat refetch, no refresh action) and GitHub tests (`github_config_test`, `github_feed_test`, `github_chat_message_test`).
  - Verified `flutter analyze` (0 issues), `flutter test` (52/52 passed), `flutter build macos`, and backend chat suites (`Chat*`: 35 tests, 0 failures).
  - **Platform verification scope:** Verified on **macOS** only; **Android**, **Windows**, and **Linux** builds/runs were **not verified** in Phase 4b. No live GitHub webhook delivery or live macOS integration test was run for 4b.
  - **Phase 4b boundary:** no notifications (Phase 5), no DLQ replay, no URL launcher, no Git actions.
- **Phase 5a (Complete — Backend Tasks):**
  - Flyway `V5__tasks_and_notifications.sql` and `V7__task_spec_statuses.sql`: `tasks` (SPEC statuses `BACKLOG`, `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `BLOCKED`, `COMPLETED`, `version` optimistic locking, optional `github_pr_url` / `github_pr_number` / `github_repo_id`), `notifications`, and indexes.
  - `com.promanage.task` (`TaskController`, `TaskService`, `TaskStatus`, `TaskEntity`, DTOs): team-scoped CRUD, SPEC role matrix (`PM`, `LEAD`, `SENIOR` full CRUD on accessible teams; `ENGINEER` status-only updates on tasks assigned to themselves; `404` for non-members), active-member assignee validation (`400`), archived-team `409`, transition & stale-version `409`, audit & outbox (`TASK_CREATED`, `TASK_ASSIGNED`, `TASK_STATUS_CHANGED`), OpenAPI updated.
  - Tests: `TaskIT` split into 6 focused tests covering PM/LEAD, SENIOR, ENGINEER, non-member 404/invalid assignee 400, SPEC status transitions & optimistic lock 409, and archived-team 409.
- **Phase 5b (Complete — Notifications, PM Audit Viewer, DLQ Management & Security Hardening):**
  - `com.promanage.notification` (`NotificationController`, `NotificationService`, `NotificationOutboxHandler`): idempotent notification creation from `TASK_CREATED`, `TASK_ASSIGNED`, `TASK_STATUS_CHANGED` via `processed_events`, paginated list with `unreadOnly`, unread count, mark-read, mark-all-read (`NotificationIT`).
  - `com.promanage.admin` (`AdminController`, `AdminAuditService`, `AdminDlqService`): PM-only audit viewer with pagination, filters, and recursive case-insensitive metadata redaction; PM-only DLQ summary, inspection, and Postgres `DEAD` retry (`ADMIN_DLQ_RETRY` audit + `409` on concurrent retry, `AdminAuditAndOutboxDlqIT` split into 3 focused tests).
  - Security hardening: replaced `InMemoryLoginRateLimiter` with atomic Lua `RedisLoginRateLimiter` + bounded in-process fallback (`MAX_FALLBACK_KEYS = 10_000`, ADR 0010) and `ClientIpResolver` trusted-proxy validation (`AuthProxyTrustIT`, `RedisLoginRateLimiterIT`).
- **Phase 5c (Complete — Flutter Tasks, Notifications, Settings/Audit/DLQ UI):**
  - `app/lib/features/tasks/`: Board (all 6 SPEC status columns) + List toggle, team & assignee filters, role-aware actions (`PM`/`LEAD`/assignee status-only), `409` error banner, Task Detail with GitHub PR metadata & copy link.
  - `app/lib/features/notifications/`: `NotificationsScreen` with `All`/`Unread only` filters, `Mark read`, `Mark all read`, safe internal deep-link routing (`isSafeDeepLinkRoute`), `30s` polling + `WidgetsBindingObserver` app-resume refresh.
  - `app/lib/features/settings/`: `SettingsScreen` (User Settings, PM-only Project Settings, Audit Viewer with filters & pagination, DLQ Console with Retry confirmation dialog) + router-level PM guards on `/admin/audit` and `/admin/dlq` (`app_router_guard_test.dart`).
  - Verified `flutter analyze` (0 issues), `flutter test` (57/57), `flutter build macos`, `integration_test/live_macos_phase5_test.dart`, bad-signature (`401`) live webhook check, and full backend `mvn -B clean verify` under Redis (`169/169`, `0` skipped) and Postgres (`169/169`, `8` `RedisOutboxIT` skipped) dispatchers.
  - **Platform verification scope:** Verified on **macOS** only; **Android**, **Windows**, and **Linux** builds/runs were **not verified**.
- **Phase 6 (Next):** Hardening, remaining notification types, and non-macOS platform verification.
- **ADRs:** `docs/adr/0003-phase2-teams-employees-and-pm-transfer.md`, `docs/adr/0004-phase2b-redis-streams-outbox.md`, `docs/adr/0005-flutter-macos-keychain-and-cleartext.md`, `docs/adr/0006-phase3-chat-and-reconciler.md`, `docs/adr/0007-github-webhook-ingestion.md`, `docs/adr/0008-github-routing-chat-and-feed.md`, `docs/adr/0009-phase4b-github-ui-and-room-discovery.md`, `docs/adr/0010-phase5b-login-rate-limiter-fail-open.md`; OpenAPI snapshot updated in `docs/openapi.json`.

### Known Debt
- **Deferred notification types & task issue link (Phase 6):** Phase 5b/5c implements notifications for `TASK_CREATED`, `TASK_ASSIGNED`, `TASK_STATUS_CHANGED`, `INVITATION`, `TEAM_MEMBERSHIP`, `LEAD_ASSIGNED`, and `GITHUB_UNASSIGNED_EVENT` (via `notifyUnassignedRepoEvents`). `CHAT_MESSAGE` and `GITHUB_ACTIVITY` notifications, plus standalone `github_issue_url` task linking (separate from `github_pr_url`), are deferred to Phase 6.
- **Testcontainers Docker 29+ CLI flags:** With Testcontainers `1.20.6` against Docker Engine 29+ (`minimum API version 1.40`), local runs require `-Dapi.version=1.44` (until Testcontainers `1.21+` upgrade) and `TESTCONTAINERS_RYUK_DISABLED=true` where Ryuk's socket is blocked.
- **Bundled multi-behaviour test methods:** `AuthLifecycleIT#fullAuthLifecycleActivationSingleUseResetRevokesSessionsAndUniformErrors`, `UserSuspensionAndRoleEnforcementIT#projectCreation409CasesInviteRoleEnforcementAndImmediateSuspension`, and several Phase 2/3a/3b multi-assertion IT flows (`EmployeeLifecycleIT`, `TeamAndHierarchyIT`, `ChatReconcilerIT`, `ChatWebSocketIT`, `ChatWebSocketLimitsIT`) cover multiple transitions per method; split into focused single-behaviour test methods during Phase 6 hardening (`TaskIT` and `AdminAuditAndOutboxDlqIT` were split in Phase 5c prep).
- **Cold-cache `GET /api/v1/chats` unread query cost:** On Redis unread cache miss (`ChatService#listMyRooms`), unread counts issue one indexed Mongo `count` query per room whose `latestSeq > lastReadSeq` (`O(rooms)` on cold start or Redis flush); consolidate into a single batched aggregation or maintained counters in Phase 6 if room counts grow.
- **Password-reset request timing difference:** `POST /api/v1/auth/password-reset/request` returns `202 Accepted` unconditionally, but active accounts perform a transactional `outbox_events` + `audit_logs` insert while unknown/inactive accounts return early; evaluate constant-time padding or rate limiting on reset requests during Phase 6 hardening.

### Sidebar Sections
- All 9 sidebar destinations (`Dashboard`, `Projects`, `Teams`, `Employees`, `Chats`, `Tasks`, `GitHub Activity`, `Notifications`, `Settings`) are implemented.
