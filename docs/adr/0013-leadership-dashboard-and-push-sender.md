# ADR 0013: Leadership Dashboard Scoping & PushSender No-Op Interface

- **Status:** Accepted
- **Date:** 2026-12-10
- **Phase:** 6b

## Context

1. **Leadership Dashboard:** Project Managers need project-wide visibility into team membership, task distribution across all 6 SPEC statuses, overdue/upcoming/unassigned work, completion progress, and outbox DLQ health. Team Leads need the exact same operational visibility scoped strictly to the teams they lead (including multi-team leadership), while Engineers and non-lead Seniors must not access leadership metrics.
2. **Push Notification Delivery:** `SPEC.md` requires an FCM-ready `PushSender` interface with a no-op default so notification business logic (`NotificationOutboxHandler` / `NotificationService`) does not couple directly to an external push vendor or require vendor credentials during MVP.

## Decision

1. **Database-Side Scoped Aggregation (`GET /api/v1/dashboard/summary`):**
   - Authorization is enforced in `DashboardService`:
     - `PM` sees all project teams (excluding `ARCHIVED` unless `includeArchived=true`) plus `dlqCount` (`outbox_events WHERE status = 'DEAD'`).
     - Non-PM callers must hold at least one `ACTIVE` `LEAD` membership in `team_memberships`; otherwise `403 Forbidden` is returned. Their summary is scoped to the teams they actively lead, and `dlqCount` is `null`.
   - Aggregations run as bounded SQL `GROUP BY` queries (`loadScopedTeams` bounded to `100`, `loadTeamMemberCounts`, `loadDistinctMemberCounts` with `COUNT(DISTINCT employee_id)` so multi-team members are never double-counted, and `loadTeamTaskAggregates` with `GROUP BY team_id, status` + PostgreSQL `FILTER (WHERE ...)` clauses for overdue, upcoming 7-day, and unassigned counts).
   - No redundant persisted statistics tables are introduced; existing indexes (`idx_tasks_team_status_updated`, `idx_notifications_user_read_created`) cover the query paths.
   - Flutter `DashboardScreen` consumes `/api/v1/dashboard/summary` and treats `403` as `null` (hiding the leadership section cleanly for Engineers without showing an error screen).

2. **`PushSender` Abstraction & `NoOpPushSender` Default:**
   - Defined `PushSender` (`send(PushNotificationPayload)` returning `PushDeliveryResult`, plus `isEnabled()`).
   - `NotificationPushConfig` registers `NoOpPushSender` with `@ConditionalOnMissingBean(PushSender.class)`.
   - `NoOpPushSender` honors `app.notifications.push.enabled` (default `false`), safely accepts payloads without attempting external network calls, rejects `null` payloads (`IllegalArgumentException`), and always returns `PushDeliveryResult(attempted=false, delivered=false, provider="noop", reason=...)` — never reporting external delivery as succeeded.
   - `NotificationService.createIdempotent(...)` returns `boolean` (`true` only when `ON CONFLICT DO NOTHING` inserted a new row), so `NotificationOutboxHandler` invokes `pushSender.send(...)` only once per newly created notification and never re-triggers push on idempotent outbox retries.

## Adding a Real Push Provider Later

To integrate FCM or APNs later without modifying `NotificationOutboxHandler` or `NotificationService`:
1. Add a new `@Component` / `@Bean` implementing `PushSender` (e.g., `FcmPushSender`) enabled via a profile or property (`@ConditionalOnProperty`).
2. Because `NotificationPushConfig` uses `@ConditionalOnMissingBean(PushSender.class)`, Spring Boot automatically wires the real `PushSender` bean instead of `NoOpPushSender`.
3. Store device registration tokens in a dedicated table/service and resolve them inside the provider implementation; `NotificationOutboxHandler` continues passing `PushNotificationPayload(userId, projectId, kind, title, body, linkRoute)`.

## Consequences

- **Positive:** Zero N+1 queries on dashboard load, strict backend authorization enforcement, zero duplicate counts for multi-team leads/members, and clean drop-in extensibility for future FCM/APNs delivery.
- **Limitations:** Team summary list is bounded to 100 teams; `recentNotifications` is bounded to 25 items; `upcomingTasks` uses a fixed 7-day horizon.
