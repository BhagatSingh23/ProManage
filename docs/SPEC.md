# SPEC: Corporate Team Management and Engineering Collaboration Platform

> This file is the source of truth. Prompts reference it and do not repeat it.
> Items marked **[MVP]** are required for the first usable release. **[Later]** items come after.
> Defaults in section 2 can be overridden; record any override as an ADR in `docs/adr/`.

## 1. Goal

A project manager (PM) organizes employees into specialized engineering teams, assigns team leads, and communicates through automatically synchronized group chats. GitHub activity is routed only to the relevant team chats. Tasks, notifications and audit logging support the workflow.

Must be a working system (real persistence, real auth, real-time chat), not a UI prototype.

**Platforms:** Android, Windows, macOS, Linux (Flutter). Out of scope: iOS, web. Windows and macOS builds require building on those host OSes.

**Scale assumptions (for sizing and perf tests):** 1 project per deployment, up to 200 employees, 30 teams, 50 msg/sec peak, 100 GitHub events/min peak, 1 to 3 backend instances.

## 2. Decisions (defaults)

| Area | Decision |
|---|---|
| Tenancy | Single project per deployment. Tables still carry `project_id` for future multi-project. |
| Repo layout | Monorepo: `/backend`, `/app`, `/deploy`, `/docs` (SPEC, ADRs, PROGRESS.md) |
| Java / Spring | Java 21, Spring Boot 3.4.x (pin exact version in the POM), Maven |
| Flutter | Latest stable channel (pin in `.fvmrc` or docs). Feature-first structure. Material 3, Riverpod, GoRouter, Dio, flutter_secure_storage |
| Databases | PostgreSQL 16, MongoDB 7, Redis 7 |
| Auth | Argon2id or bcrypt hashing. JWT access token (15 min). Opaque rotating refresh token (14 days), stored hashed in Postgres, with reuse detection that revokes the token family. |
| WebSocket | Raw WebSocket, JSON envelope `{type, id, ts, payload}`. Auth via short-lived one-time ticket obtained over REST (`POST /ws/ticket`), sent in the connection URL or first frame. Not STOMP. |
| Multi-instance fan-out | Redis pub/sub broadcasts chat events to all backend instances |
| Async backbone | Transactional outbox table in Postgres, poller publishes to **Redis Streams** (consumer groups). Retries with exponential backoff and jitter, max attempts then dead-letter stream, plus an admin retry endpoint. |
| GitHub | Target: GitHub App. **[MVP]** may use per-repo webhooks with a per-repo secret. Both feed the same normalizer, so the switch is isolated to the ingestion adapter. |
| Attachments | S3-compatible storage (MinIO in Compose). 25 MB limit, content-type allowlist. Virus scanning **[Later]**. |
| Email | SMTP. Mailpit in dev Compose. |
| Migrations | Flyway (Postgres). Mongo indexes created by a versioned initializer, documented in `docs/mongo.md`. |
| Tests | JUnit 5 + Testcontainers (Postgres, Mongo, Redis). Flutter: flutter_test, integration_test. |
| API | REST under `/api/v1`. Errors as RFC 7807 problem+json. Cursor pagination for chat and feeds, page/size for directories. OpenAPI via springdoc. |
| Observability | Structured JSON logs, correlation ID per request/job, Actuator health/readiness, Micrometer metrics (outbox lag, DLQ size, WS connections). |

## 3. Source of truth

| Entity | Owner | Notes |
|---|---|---|
| Users, employees, projects, teams, team memberships, roles, leadership | PostgreSQL | |
| Chat rooms and chat membership | PostgreSQL | Authorization checks always read Postgres (cached in Redis, invalidated on change) |
| Chat messages, reactions, read cursors | MongoDB | Messages reference `roomId`, `senderUserId`. Read cursor = last read message id per (room, user). |
| Unread counts | Derived | Computed from read cursors, cached in Redis, rebuildable |
| GitHub repositories, mappings, routing rules | PostgreSQL | |
| Normalized GitHub events and delivery records | MongoDB | Dedup key = GitHub delivery ID (unique index) |
| Tasks, notifications, audit log, outbox, job state | PostgreSQL | |
| Attachments | Object storage | Metadata on the message in MongoDB |

No entity is authoritative in two stores. Mongo stores only IDs of Postgres entities and never copies their mutable fields (display names are resolved at read time or snapshotted explicitly and labeled as snapshots).

## 4. Domain rules

### Organization
- Hierarchy: Project → PM → Teams → (Team Lead, Senior Engineers, Engineers).
- Default teams on project creation: Frontend, Backend, Database, DevOps, QA. PM can create, rename, archive and configure more. **[MVP]**
- Roles are **per team** (`team_memberships.role` ∈ LEAD, SENIOR, ENGINEER). There is no global engineer role. Global roles are only: PM, EMPLOYEE (plus SUSPENDED status).
- PM is implicitly a member of every team, including future ones. Store as a real membership row with role PM, created by the team-creation transaction.
- Exactly one active LEAD per team (partial unique index in Postgres). A lead must be a member of that team. One person may lead several teams.
- Employee records can exist without a user account. Invitation creates the account activation flow. **[MVP]**

### Edge-case decisions
- **Removing or suspending the current lead:** rejected unless the same request names a replacement. Suspending a user who leads teams requires reassignment first.
- **Archived team:** chat becomes read-only, repo mappings pause (events stored but not delivered), members keep read access to history.
- **PM transfer:** explicit operation, atomic, audited. The new PM is added to all teams and the leadership chat, the old PM is removed from the PM role.
- **Leaving employee:** membership removed, chat access revoked, historical messages retained with the sender shown by display name snapshot.
- **Retention:** chat messages retained indefinitely by default (configurable). GitHub events 90 days (configurable). Audit logs never deleted by the app.

## 5. Chat

- One team chat per team, created automatically and permanently linked via `team_id`. One leadership chat per project (`project_id`), containing PM + all active leads, deduplicated.
- Membership is **derived** from team membership and leadership state by a reconciler, not hand-edited:
  - Desired members of team chat = team members + PM.
  - Desired members of leadership chat = PM + distinct active leads.
  - The reconciler computes the diff against current chat members and applies it idempotently. It is triggered by outbox events and by a periodic safety sweep.
- Membership events for the same team are processed **in order** (stream partition key = team id) and reconciliation is state-based (not event-replay), so a late "remove" can never resurrect a ghost member.
- Removal ends access for future messages, history stays for authorized users. Emit system messages for joins, leaves and lead changes.
- Features **[MVP]**: real-time messaging, persisted history with cursor pagination, timestamps, sender info, unread counts, read receipts, typing indicators, reply-to, system messages, GitHub messages (distinct type), reconnect with missed-message catch-up (client sends last seen message id).
- Features **[MVP-late]**: edit and delete (author, or PM/lead moderation), message search (Mongo text index), attachments.
- Authorization is enforced server-side on REST and WebSocket (on connect, on subscribe, on every send).

## 6. GitHub integration

- Supported events: push, pull_request (opened, synchronize/updated, closed, merged), pull_request_review submitted, issues (opened, edited, closed), create/delete branch, release published, workflow_run completed. **[MVP]**: push, pull_request (opened, closed, merged), workflow_run. The rest are **[Later]** and must be addable by registering a new handler only.
- Pipeline: verify HMAC-SHA256 signature on the raw body (constant-time compare) → reject if invalid → dedupe on `X-GitHub-Delivery` → validate payload → identify repo → normalize → store → outbox → route → deliver → record delivery status.
- **Routing:** repo → team mappings (many to many). Optional per-mapping filters: event types, branch patterns, labels. No mapping means store only, and optionally notify the PM (project setting `notifyUnassignedRepoEvents`). Never broadcast to unrelated teams.
- Duplicate deliveries and GitHub retries must be idempotent end to end (unique key on delivery ID + team id for message creation).
- **Out-of-order events:** handlers must not assume prior events. A merge without a prior "opened" still renders correctly from its own payload.
- **Unknown actor:** if the GitHub username matches no employee, show the GitHub login as-is.
- Message includes repo, actor, event type, branch/PR info, timestamp and link. Example: `Bhagat pushed 3 commits to feature/authentication in backend-api.`
- Never log secrets or full payloads. Webhook payloads never change roles or permissions.

## 7. Tasks **[MVP-late]**

Fields: title, description, project, team, assignee, priority, status (BACKLOG, TODO, IN_PROGRESS, IN_REVIEW, BLOCKED, DONE), creator, created/updated/due dates, optional linked GitHub issue/PR URLs. Board and list views. PM sees all. Leads manage tasks for their teams. Assignees can update status of their own tasks. Not a Jira replacement.

## 8. Permissions (enforced on the backend)

| Capability | PM | Lead (own teams) | Senior | Engineer |
|---|---|---|---|---|
| Manage employees, projects, repos, settings | ✔ | | | |
| Create/archive teams, assign leads | ✔ | | | |
| Manage team membership | ✔ | ✔ (not leads/PM) | | |
| Team chat | ✔ all | ✔ own | ✔ own | ✔ own |
| Leadership chat | ✔ | ✔ | ✘ | ✘ |
| Create/assign tasks | ✔ all | ✔ own teams | delegated | ✘ |
| Update task status | ✔ | ✔ | ✔ | ✔ own tasks |
| View team GitHub events | ✔ all | ✔ own | ✔ own | ✔ own |
| Audit log, failed jobs | ✔ | ✘ | ✘ | ✘ |

## 9. Async and reliability

- Every critical state change writes its outbox event in the **same transaction** as the change.
- Required: retries with exponential backoff and jitter, DLQ, idempotent consumers (processed-event table or natural keys), status tracking (PENDING, PROCESSING, DONE, FAILED, DEAD), graceful shutdown (finish or release in-flight jobs), crash recovery (stale PROCESSING items reclaimed after a visibility timeout).
- Admin API and screen: list failed/dead jobs, inspect, retry.
- No fire-and-forget for membership, chat creation or GitHub delivery.

## 10. Notifications and audit

- In-app notifications with unread counts and history for: invitations, membership changes, lead assignment, new messages (batched), task assignment/status, relevant GitHub events, leadership announcements. Users only see notifications they are authorized for. **[MVP]**: membership, lead, invitation, messages.
- FCM-ready design via a `PushSender` interface with a no-op default. Desktop OS notifications via a platform interface **[Later]**.
- Audit log (append-only, DB-level: revoke UPDATE/DELETE for the app role). Records: actor, action, target type/id, timestamp, metadata. Covers employee, team, lead, membership, role, repo mapping and settings changes. PM can search and filter.

## 11. UI

Desktop: persistent sidebar (Dashboard, Projects, Teams, Employees, Tasks, Chats, GitHub Activity, Notifications, Settings). Android: bottom navigation + drawer. Light and dark themes. Every screen has loading, empty, error and success states. No dead navigation items: a section not yet built shows a clear "coming in phase N" placeholder that is tracked in PROGRESS.md.

Screens (**[MVP]** marked): Login ✔, Activation ✔, Dashboard ✔, Employee directory ✔, Employee profile, Team directory ✔, Team details ✔, Hierarchy visualization, Create team ✔, Assign lead ✔, Manage membership ✔, Leadership dashboard, Team chat ✔, Leadership chat ✔, GitHub feed ✔, Repo configuration ✔, Task board, Task details, Notifications ✔, User settings, Project settings, Audit viewer.

## 12. Testing and acceptance

Testcontainers for all three datastores. Core acceptance tests (each automated):

1. **Chat creation:** Given a PM, when a team is created, then within the outbox processing window a team chat exists linked to the team and the PM is a member.
2. **Add member:** Given a team, when an employee is added, then they appear in the chat member list and the chat is visible in their list; history is preserved.
3. **Remove member:** when removed, then REST and WebSocket access are denied and no new messages are delivered.
4. **Multi-team independence:** a person is SENIOR in Backend and ENGINEER in Database; changing one does not affect the other.
5. **Leadership dedupe:** a person leads 3 teams, then they appear once in the leadership chat. Removing 2 leaderships keeps them; removing the third removes them.
6. **Single lead:** concurrently assigning two leads to one team results in exactly one active lead (DB constraint test).
7. **Routing:** a push to a repo mapped to Backend appears in Backend chat only.
8. **Unmapped repo:** the event is stored, not delivered; PM is notified only if the setting is enabled.
9. **Idempotency:** delivering the same webhook delivery ID 5 times (including concurrently) produces exactly 1 chat message per target team.
10. **Signature:** invalid or missing signature returns 401 and stores nothing.
11. **Access control:** an engineer in Team A cannot read Team B's chat (REST and WebSocket) or the leadership chat; the PM can read all.
12. **Outbox recovery:** Given 5 pending outbox events and the backend killed mid-processing, then after restart all 5 are processed exactly once.
13. **Retry and DLQ:** a consumer that always fails is retried with backoff, lands in the DLQ, appears in the admin list, and succeeds after retry once the fault is fixed.
14. **Reconnect:** a WebSocket client disconnected for 30s receives missed messages on reconnect without duplicates.
15. **Lead removal rule:** removing a sole lead without a replacement is rejected.

Flutter: widget, state, navigation, auth-flow, team-management, chat and task tests.

## 13. Deployment

Docker Compose (Postgres, Mongo, Redis, MinIO, Mailpit, backend), `.env.example`, profiles for dev/test/prod, health and readiness checks, Flyway migrations, seed data for dev only, docs for GitHub webhook setup (including ngrok-style tunnel for local), Android and desktop build instructions. No real secrets in the repo.

## 14. Working agreements for the AI

1. Before each phase: list assumptions and ask at most 5 clarifying questions, and **stop** for approval of the plan.
2. Implement only the current phase. Each phase ends with a runnable vertical slice (backend + UI for what was built).
3. Inspect existing files before changing them. Never overwrite working code blindly.
4. Never claim something is complete or passing unless it was run. Paste the actual test command and output summary.
5. No mock data in place of real functionality, except explicitly labeled dev seed data.
6. Definition of done for a phase: builds clean, tests pass, migrations apply on a fresh DB, OpenAPI updated, `docs/PROGRESS.md` updated (done / in progress / decisions / known gaps).
7. Record significant choices as short ADRs in `docs/adr/`.
8. At the end of a phase, summarize, list files changed, report tests, and list incomplete work. Do not write the next phase's prompt; update PROGRESS.md.

## 15. Phases

1. **Foundation:** repo layout, Compose, Flyway baseline, auth (login, refresh, logout, activation, reset), project + PM, Flutter shell with theme, routing, login flow.
2. **Employees and teams:** directory, invitations, teams, per-team roles, lead rules, hierarchy view, audit for these actions, outbox table and poller.
3. **Chat:** reconciler, team and leadership chats, messages, WebSocket, unread/read, reconnect, access control.
4. **GitHub:** repo connection, webhook ingestion, signature, dedupe, normalization, routing rules, delivery to chats, activity feed.
5. **Tasks, notifications, audit viewer, admin job console.**
6. **Hardening:** security review, perf test against section 1 targets, build artifacts, docs.
