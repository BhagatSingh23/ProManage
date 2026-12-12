# ProManage Phase 6 & Phase 3d Plan — CI, Chat 3d, Hardening & Production Readiness

Date: 2026-12-10
Status: Phase 6a, 3d, 6b and 6c implemented; Stage 3 (SPEC §11 screen audit),
Stage 4a (P1 findings F1, F2, F3) and Stage 4b (F4-F14, closed by the Stage A-D
Final Closure) complete. See the status summary at the end of this document.

## Execution Sequence

1. **Phase 6a — GitHub Actions CI & Security Scanning** (first)
2. **Phase 3d — Chat Edit, Delete, Search & Attachments** (with pinned MinIO + ADR 0012)
3. **Phase 6b — Leadership Dashboard & `PushSender` No-Op Interface**
4. **Phase 6c — Remaining Hardening, Endpoint-Discovered Auth Matrix, Prod Compose, Load Script & Test Splits**

---

## Detailed Plan: Phase 6a (GitHub Actions CI)

All workflow `uses:` references in `.github/workflows/` will be **pinned to full 40-character commit SHAs** with a comment noting the human-readable tag.

1. **`.github/workflows/backend-ci.yml` (`ubuntu-latest`):**
   - Matrix over `dispatcher: [redis, postgres]`:
     - `redis`: `TESTCONTAINERS_RYUK_DISABLED=true mvn -B clean verify`
     - `postgres`: `TESTCONTAINERS_RYUK_DISABLED=true mvn -B clean verify -Dapp.outbox.dispatcher=postgres`
   - Uploads `backend/target/surefire-reports` and `backend/target/failsafe-reports` on failure.
2. **`.github/workflows/flutter-ci.yml`:**
   - `analyze-and-test` (`ubuntu-latest`): `cd app && flutter analyze && flutter test`.
   - `build-desktop` matrix:
     - `macos-latest`: `cd app && flutter build macos --release`
     - `windows-latest`: `cd app && flutter build windows --release`
     - `ubuntu-latest`: install `clang cmake ninja-build pkg-config libgtk-3-dev libsecret-1-dev` -> `cd app && flutter build linux --release`
   - `build-android` (`ubuntu-latest`, Java 21 + Android SDK): `cd app && flutter build apk --release`.
3. **`.github/workflows/security-scan.yml` (`ubuntu-latest`):**
   - **Secret scanning:** `gitleaks/gitleaks-action` (pinned SHA) over full git history.
   - **Dependency scanning:** `aquasecurity/trivy-action` (`scan-type: fs`, `scanners: vuln`) on `backend/` (`pom.xml`) and `app/` (`pubspec.lock`), plus `flutter pub outdated`.
   - **Container image scanning:** build `backend/Dockerfile` (`promanage-backend:ci`) and run `trivy-action` (`scan-type: image`, `severity: HIGH,CRITICAL`).
4. **`.github/workflows/compose-smoke.yml` (`ubuntu-latest`):**
   - Boots `deploy/docker-compose.yml` on fresh volumes (`docker compose up -d --build --wait`).
   - Runs automated round-trip smoke script:
     - Bootstrap PM activation via Mailpit, project creation, team creation, employee invite/activation, task create/assign, notification verification, and `deploy`/repo `verify-live-ws.py` (connect, send, removal while connected, backend restart, catch-up with zero duplicates — automating SPEC Acceptance Test #20).
   - Tears down with `docker compose down -v` in `if: always()`.

**6a Acceptance Criteria & Stop Point:** All 4 workflows pass on GitHub Actions (or locally validated via `actionlint` / Docker / `act` where GitHub runners are remote) and `docs/BUILD.md` documents local & CI build commands. Stop for review before 3d.

---

## Detailed Plan: Phase 3d (Chat Edit, Delete, Search & Attachments)

### 1. Architecture & Storage Decision (ADR 0012)
- **Storage choice:** Pin **MinIO** (`minio/minio:RELEASE.2025-02-18T16-25-55Z` in `deploy/docker-compose.yml`, S3-compatible) behind `AttachmentStorage` (`MinioAttachmentStorage`), reversing ADR 0002's Phase 1 deferral.
- **No direct DB binary storage:** Only object keys, filename, content type, and byte size are stored in MongoDB `messages.attachments[]`.

### 2. Backend Changes (`com.promanage.chat`)
- **Message Edit:** `PATCH /api/v1/chats/{roomId}/messages/{messageId}`
  - Author-only, `USER` messages only (`403` for non-author, `400` for non-`USER`, `404` for non-members/missing, `409` in `READ_ONLY`/archived rooms).
  - Sets `editedAt` and `body` in MongoDB `messages`; publishes `message.updated` over Redis pub/sub + WebSocket.
- **Message Soft Delete:** `DELETE /api/v1/chats/{roomId}/messages/{messageId}`
  - Author, team `LEAD` (for that team's room), or `PM` (`403` otherwise, `404` non-member, `409` in `READ_ONLY`).
  - Sets `deletedAt` and clears `body` / `attachments` in MongoDB; publishes `message.deleted` over Redis pub/sub + WebSocket.
- **Message Search:** `GET /api/v1/chats/{roomId}/messages/search?q=...&limit=...&before=...`
  - MongoDB migration `003_chat_search_indexes` adds text index on `messages.body` (with `roomId` filter).
  - Enforces active `chat_members` check (`404` for non-members), excludes soft-deleted messages (`deletedAt == null`), cursor-paginated.
- **Attachments:**
  - `POST /api/v1/chats/{roomId}/attachments/presign` (validates active membership, non-`READ_ONLY`, MIME allowlist `image/png`, `image/jpeg`, `image/webp`, `application/pdf`, `text/plain`, max `10 MB`; returns `{attachmentId, uploadUrl, objectKey}`).
  - `POST /api/v1/chats/{roomId}/messages` accepts optional `attachmentIds[]` (max 5), verifies object metadata in MinIO before persisting `attachments[]`, and returns short-lived presigned GET URLs on message fetch.

### 3. Flutter 3d Changes (`app/lib/features/chat/`)
- Context menu on own `USER` messages for **Edit** (inline/dialog) and **Delete** (confirmation dialog); `PM`/`LEAD` also see **Delete** on team messages.
- Render `(edited)` label and `Message deleted` placeholder on WS `message.updated` / `message.deleted`.
- In-room search bar (`ChatRoomScreen`) calling `/messages/search`.
- Attachment picker (`file_selector` / `file_picker`), upload progress via presigned PUT URL, and attachment chips/preview.

### 4. Phase 3d Tests
- `Chat3dIT`: author-only edit, author/LEAD/PM delete, `READ_ONLY` `409`, search scoping + `404` non-member + soft-delete exclusion, presign MIME/size validation, MinIO upload + message attach round trip.
- Flutter widget tests for edit/delete UI, WS `message.updated`/`message.deleted` state reduction, search bar, and attachment rendering.

---

## Phase 6b & 6c Scope (After 6a and 3d)

1. **Leadership Dashboard & `PushSender` No-Op (6b):**
   - `GET /api/v1/dashboard/summary` (PM & team leads: task counts by SPEC status per team, unassigned/overdue counts, DLQ count for PM).
   - `PushSender` interface + `@ConditionalOnMissingBean` `NoOpPushSender` wired into `NotificationOutboxHandler`.
2. **Endpoint-Discovered Authorization Matrix (`AuthorizationMatrixIT`):**
   - Injects Spring `RequestMappingHandlerMapping` to enumerate **every registered controller endpoint** and asserts every non-public route is covered by explicit role expectations (`Unauthenticated 401`, `PM`, `LEAD`, `SENIOR`, `ENGINEER`, `Non-member 404/403`) so newly added endpoints fail the test if omitted.
3. **Security Hardening:**
   - WebSocket origin validation (`APP_WS_ALLOWED_ORIGINS`), closed CORS configuration, Actuator & Swagger/OpenAPI disabled in `prod`, TLS + HSTS (`Strict-Transport-Security`) reverse-proxy guidance, JWT signing key rotation (`kid` support / documented procedure), log redaction audit across Logback JSON logs, and rate limiting on **every public endpoint** (`/api/v1/auth/login`, `/api/v1/auth/refresh`, `/api/v1/auth/password-reset/request`, `/api/v1/auth/activate`, `/api/v1/github/webhooks/{connectionId}`).
4. **Production Compose, Runbook & Build Docs:**
   - `deploy/docker-compose.prod.yml`: no published Postgres/Redis/Mongo ports, no dev secrets/defaults, `SPRING_PROFILES_ACTIVE=prod`.
   - `docs/RUNBOOK.md`: immutable migrations policy, backup/restore procedures (`pg_dump`/`pg_restore`, `mongodump`/`mongorestore`, Redis AOF/RDB), JWT & webhook secret rotation, DLQ replay.
   - `docs/BUILD.md`: Android APK, macOS, Windows, and Linux build instructions.
5. **Performance Load Script (Outside `mvn verify`):** — **Done in Stage 4a closure (2026-12-11).**
   - `scripts/perf-load.py` runs against live Compose with 120 WebSocket users, 50 msg/s, 100 webhooks/min, concurrent REST, for 5 minutes, and reports REST results, WS fan-out latency and outbox lag with host hardware specs.
   - Latest result: `PASS`, exit 0. `ready=120`, `sent=15000 acks=15000`, `delivered=60000/60000 lost=0 duplicates=0`, fan-out p50=5.5ms / p95=16.4ms / p99=178.3ms, outbox lag max 2.075s, `dlq_count_max=0`. Host `Apple M3, 8 cores, 8 GB`.
   - The probe advances on an absolute schedule and fails on any lost or duplicate delivery, connect/auth failure, or DLQ growth.
   - Optimize `GET /api/v1/chats` cold-cache unread query (`O(rooms)` -> batched aggregation). — done in Stage B/D.
6. **Remaining Bundled-Test Splits & Debt Closure:**
   - Split `AuthLifecycleIT`, `UserSuspensionAndRoleEnforcementIT`, `EmployeeLifecycleIT`, `TeamAndHierarchyIT`, `ChatReconcilerIT`, `ChatWebSocketIT`, `ChatWebSocketLimitsIT`.
   - Close `github_issue_url` task link debt and remaining notification types (`CHAT_MESSAGE`, `GITHUB_ACTIVITY`).

---

## Stage 3 — SPEC §11 Screen Audit (Complete, 2026-12-10)

Deliverable: `docs/SCREEN-AUDIT.md`. 32 requirements: 18 PASS, 9 PARTIAL,
0 FAIL, 5 NOT TESTED. No P0. Gap-to-stage mapping:

| Gap | Priority | Target stage |
|---|---|---|
| F1 Project settings stub (no update endpoint or form) | P1 | **Done in Stage 4a** |
| F2 Task due dates not settable in UI (dashboard overdue/upcoming wrong) | P1 | **Creation and display done in Stage 4a**; editing goes with F6 |
| F3 No widget tests for create team, activation, assign lead | P1 | **Done in Stage 4a** |
| F4 No paging on teams, employees, tasks, notifications | P2 | Stage 4, item 4 |
| F5 Tasks screen has no refresh; SENIOR create allowed by API but hidden | P2 | Stage 4, item 5 (needs ADR decision) |
| F6 Task details cannot edit fields the API supports | P2 | Stage 4, item 5 |
| F7 Audit viewer has no free-text search | P2 | Stage 4, item 6 |
| F8 Silent notification and mutation failures | P2 | Stage 4, item 6 |
| F9 Hierarchy is a card list, not a visualization | P2 | Stage 4, item 7 (or ADR to accept list) |
| F10 Leadership chat UI not asserted | P2 | Stage 4, item 7 |
| F11 User settings is identity + theme only | P2 | Stage 4, item 7 (or confirm out of scope) |
| F12 Mobile shell untested; bottom-bar selection approximate | P3 | Stage 4, item 8 |
| F13 `ComingSoonScreen` unused | P3 | Stage 4, item 8 |
| F14 Light/dark themes unverified visually | P3 | Stage 5 (manual/UI pass) |

Stage 3 produced no code change; the audit found no security bypass.

---

## Stage 4a — P1 Functional Gap Remediation (Complete, 2026-12-10)

Scope: F1, F2 (creation and display) and F3 only. Evidence and limits are in
`docs/SCREEN-AUDIT.md` section 11.

| Item | Change | Tests |
|---|---|---|
| F1 project settings | `PATCH /api/v1/projects/current` (PM only in the filter chain and with `@PreAuthorize`, ACTIVE-PM membership re-check, validation, `PROJECT_UPDATED` audit, `findByIdForUpdate`); `_ProjectSettingsTab` became a form with success/error banners and dashboard refresh; `docs/openapi.json` updated | `ProjectSettingsIT` (4), `project_settings_test.dart` (6) |
| F2 task due dates | Date picker + clear in the New Task dialog; a local day maps to 23:59:59.999 local in UTC; dates shown on cards and details; dashboard summary invalidated after create/status change; malformed dates `400` | `task_due_date_test.dart` (3 unit + 5 widget + 3 payload, 11 total), `TaskIT` (2 new methods) |
| F3 workflow tests | Create team (validation, success, 409, busy), activation (validation, success, 410, double submit), assign lead (success, 403) | `team_workflows_test.dart` (6), `activation_flow_test.dart` (4) |

Audit status after Stage 4a: 22 PASS, 7 PARTIAL, 0 FAIL, 3 NOT TESTED.
Initial verification: backend `212/0/0/0` (Redis) and `212/0/0/8 skipped`
(Postgres), `flutter analyze` clean, `flutter test` 96/96, macOS release build
48.3 MB.

**Closure checkpoint (2026-12-11):** the F2 date cases gained widget and payload
tests (`task_due_date_test.dart` now 11 tests), the performance harness was
corrected, and the full probe passed. Backend `235/0/0/0` (Redis),
`flutter analyze` clean, `flutter test` 117. See `docs/SCREEN-AUDIT.md`
sections 12 and 13. Stage 4b (F4-F14) was not part of that checkpoint; the
Stage A-D Final Closure later closed it.

---

## Full 20-Row SPEC Acceptance Matrix (Current Honest Status)

| # | SPEC Acceptance Criterion | Status | Current / Planned Coverage |
|---|---|---|---|
| 1 | Bootstrap PM seeded without password & activated via single-use token | `passing` | `AuthLifecycleIT`, `MigrationAndSecurityRolesIT` |
| 2 | Login rate limiting & uniform 401 responses | `passing` | `RedisLoginRateLimiterIT`, `AuthProxyTrustIT` |
| 3 | Refresh token rotation with 10s grace window & family revocation | `passing` | `RefreshTokenRotationIT` |
| 4 | PM-only project creation & employee invite/activation lifecycle | `passing` | `UserSuspensionAndRoleEnforcementIT`, `EmployeeLifecycleIT` |
| 5 | Team CRUD, lead assignment (`previousLeadRole`), sole-lead guard, archive | `passing` | `TeamAndHierarchyIT` |
| 6 | Atomic PM transfer & per-request DB role/status enforcement | `passing` | `PmTransferIT`, `UserSuspensionAndRoleEnforcementIT` |
| 7 | Sharded Redis Streams outbox ordering, lease handoff, DLQ & Postgres parity | `passing` | `RedisOutboxIT`, `OutboxDispatcherIT` |
| 8 | Chat room reconciliation on team/member/lead/PM changes (idempotent) | `passing` | `ChatReconcilerIT` |
| 9 | Chat REST pagination, `clientMessageId` dedupe, unread counts & cursors | `passing` | `ChatRestIT` |
| 10 | WebSocket ticket auth (`GETDEL`), fan-out, revocation & reconnect catch-up | `passing` | `ChatWebSocketIT`, `ChatWebSocketLimitsIT`, `ChatWebSocketRateLimitIT` |
| 11 | GitHub connection/secret encryption (`AES-256-GCM`) & HMAC raw-body ingest | `passing` | `GithubWebhookIngestIT`, `GithubSecretCipherTest` |
| 12 | GitHub event routing, branch/label filters, `GITHUB` chat & activity feed | `passing` | `GithubRoutingIT`, `GithubRetentionIT` |
| 13 | Team-scoped Tasks CRUD, 6 SPEC statuses, optimistic lock & archived `409` | `passing` | `TaskIT` |
| 14 | Notifications (task, invitation, membership, lead, unassigned-GitHub) & isolation | `passing` (partial types; `CHAT_MESSAGE`/`GITHUB_ACTIVITY` `missing`) | `NotificationIT` (remaining types in Phase 6c) |
| 15 | PM-only Audit Viewer with recursive secret redaction | `passing` | `AdminAuditAndOutboxDlqIT` |
| 16 | PM-only DLQ inspection & idempotent retry (`409` on concurrent retry) | `passing` | `AdminAuditAndOutboxDlqIT` |
| 17 | Chat edit, delete, search, and MinIO attachments (Phase 3d) | `passing` | `Chat3dIT`, `chat_3d_test.dart`, ADR 0012 |
| 18 | Endpoint-discovered authorization matrix & public endpoint rate limits | `passing` | `AuthorizationMatrixIT`, `PublicEndpointRateLimitIT` (Phase 6c) |
| 19 | Multi-platform CI builds (macOS/Windows/Linux/Android APK) & security scans | `partial` (macOS built locally; other targets need CI runners) | `flutter-ci.yml` and `security-scan.yml` exist; wait for a GitHub Actions run |
| 20 | End-to-end live Compose round trip + backend restart catch-up & perf targets | `passing` locally | Five-minute probe `PASS` (`docs/perf/2026-12-11-load.txt`); `compose-smoke.yml` not run on a runner yet |

---

## Status Summary

- **Done:** Phase 6a-6c, 3d, the SPEC §11 screen audit (Stage 3), Stage 4a, Stage 4b / F4-F14 through the Stage A-D Final Closure, and the 2026-12-12 ops hardening (load evidence in `docs/perf/2026-12-11-load.txt`, production rate-limit guard, GitHub key canary degrade mode). Backend `244` tests, Flutter `118` tests.
- **Needs CI:** `.github/workflows/backend-ci.yml`, `flutter-ci.yml`, `security-scan.yml` and `compose-smoke.yml` have not run on GitHub runners.
- **Needs a device or GUI:** Android, Windows and Linux runtime; the live macOS GUI integration tests; a visual check of the GitHub unreadable-secret banner and the forms.
- **Known limitations:** no push provider (no-op sender), no `JWT_SECRET` overlap window, no in-place GitHub encryption-key rotation, and no local Android/Windows/Linux run.
