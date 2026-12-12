# SPEC acceptance matrix

Every acceptance test from `docs/SPEC.md` with the automated test that proves it.
Status values: **automated**, **live-only** (needs a running stack or GUI), **missing**.

| # | Acceptance criterion | Status | Evidence |
|---|---|---|---|
| 1 | Bootstrap PM is seeded without a password and activated with a single-use token | automated | `AuthLifecycleIT` (activation, reuse rejected, expired token) |
| 2 | Login is rate limited and failures return a uniform 401 | automated | `RedisLoginRateLimiterIT`, `AuthLifecycleIT` |
| 3 | Refresh rotation with a 10 s grace window and family revocation | automated | `RefreshTokenRotationIT` |
| 4 | PM-only project creation and employee invite/activation lifecycle | automated | `UserSuspensionAndRoleEnforcementIT`, `EmployeeLifecycleIT` |
| 5 | Team CRUD, lead assignment with `previousLeadRole`, sole-lead guard, archive | automated | `TeamAndHierarchyIT` |
| 6 | Atomic PM transfer and per-request role/status enforcement | automated | `PmTransferIT`, `UserSuspensionAndRoleEnforcementIT` |
| 7 | Sharded outbox ordering, lease handoff, DLQ and Postgres parity | automated | `RedisOutboxIT`, `OutboxDispatcherIT` |
| 8 | Chat room reconciliation is idempotent across team and member changes | automated | `ChatReconcilerIT` |
| 9 | Chat REST pagination, `clientMessageId` dedupe, unread counts, cursors | automated | `ChatRestIT` |
| 10 | WebSocket ticket auth, fan-out, revocation, reconnect catch-up | automated | `ChatWebSocketIT`, `ChatWebSocketLimitsIT`, `ChatWebSocketRateLimitIT` |
| 11 | GitHub connection secret encryption and HMAC ingest over the raw body | automated | `GithubWebhookIngestIT`, `GithubSecretCipherTest` |
| 12 | GitHub routing with branch/label filters, `GITHUB` chat and feed | automated | `GithubRoutingIT`, `GithubRetentionIT` |
| 13 | Team-scoped tasks, six SPEC statuses, optimistic lock, archived 409 | automated | `TaskIT` |
| 14 | Notifications for tasks, invitations, membership, lead changes, chat messages, GitHub activity, and unassigned GitHub events, with isolation | automated | `NotificationIT`, `ChatWebSocketIT` (`CHAT_MESSAGE`, `GITHUB_ACTIVITY`, cross-context `room.focus` suppression) |
| 15 | PM-only audit viewer with recursive secret redaction | automated | `AdminAuditAndOutboxDlqIT` |
| 16 | PM-only DLQ inspection and idempotent retry (`409` on concurrent retry) | automated | `AdminAuditAndOutboxDlqIT` |
| 17 | Chat edit, soft delete, search and MinIO attachments | automated | `Chat3dIT`, `app/test/features/chat/chat_3d_test.dart` |
| 18 | Every endpoint has an explicit authorization decision; public endpoints have rate limits | automated | `AuthorizationMatrixIT`, `PublicEndpointRateLimitIT` |
| 19 | PM-only DLQ inspection and retry | automated | `AdminAuditAndOutboxDlqIT` |
| 20 | End-to-end live round trip, restart catch-up, duplicate delivery, perf targets | automated in CI (`compose-smoke`), unproven until the first CI run | `.github/workflows/compose-smoke.yml`, `deploy/scripts/verify-live-ws.py`; perf measured via `scripts/perf-load.py` |

## Security checks added in Phase 6c

| Check | Test |
|---|---|
| New endpoint without an authorization decision fails the build | `AuthorizationMatrixIT.everyRegisteredEndpointHasAnAuthorizationExpectation` |
| Public route set is an explicit allowlist | `AuthorizationMatrixIT.publicEndpointsAreAnExplicitAllowlist` |
| Anonymous callers get 401 everywhere except public routes | `AuthorizationMatrixIT.anonymousRequestsAreRejectedExceptOnPublicEndpoints` |
| Non-managers get 403 on PM and leadership routes | `AuthorizationMatrixIT.nonManagerIsForbiddenOnProjectManagerAndLeadershipEndpoints` |
| Valid tokens are never rejected by the filter chain | `AuthorizationMatrixIT.authenticatedEndpointsNeverRejectAValidTokenAtTheFilterChain` |
| Production refuses dev defaults | `ProductionConfigValidatorTest` (9 cases) |
| Public and ticket endpoints are rate limited | `PublicEndpointRateLimitIT` |
| Socket origin policy | `WsOriginHandshakeInterceptorTest` |
| Credentials never reach the log | `LogRedactionIT` |

## Not covered by an automated test

- Windows, Linux and Android builds and runtime (no CI run yet; see the final report).
- Live macOS GUI integration tests in this session (`live_macos_*`); the chat test
  needs an unlocked GUI session.
- Real GitHub delivery from github.com (signed MockMvc and live `curl` only).
- Performance targets; `scripts/perf-load.py` measures but does not assert.

## Coverage Breakdown (20 Acceptance Criteria)

- **Backend tests (19 of 20):** `#1`–`#19` are covered by backend JUnit/Testcontainers integration tests (`AuthLifecycleIT`, `RedisLoginRateLimiterIT`, `RefreshTokenRotationIT`, `UserSuspensionAndRoleEnforcementIT`, `EmployeeLifecycleIT`, `TeamAndHierarchyIT`, `PmTransferIT`, `RedisOutboxIT`, `OutboxDispatcherIT`, `ChatReconcilerIT`, `ChatRestIT`, `ChatWebSocketIT`, `ChatWebSocketLimitsIT`, `ChatWebSocketRateLimitIT`, `GithubWebhookIngestIT`, `GithubRoutingIT`, `GithubRetentionIT`, `TaskIT`, `NotificationIT`, `AdminAuditAndOutboxDlqIT`, `Chat3dIT`, `AuthorizationMatrixIT`, `PublicEndpointRateLimitIT`).
- **Flutter tests:** `#17` (`app/test/features/chat/chat_3d_test.dart`) plus UI/router/task/team/notification/settings widget & controller tests (`112/112` tests).
- **CI only (1 of 20):** `#20` (`compose-smoke.yml`, `backend-ci.yml`, `flutter-ci.yml`, `security-scan.yml`) — automated in CI, unproven until the first CI run.
