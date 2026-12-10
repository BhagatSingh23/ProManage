# ADR 0010: Phase 5 Tasks, Notifications, Audit Viewer, DLQ Replay, and Redis Login Rate Limiting

- **Status:** Accepted (Phase 5a/5b)
- **Date:** 2026-12-09

## Context
Phase 5 completes the core operational workflow of ProManage: team-scoped task tracking, outbox-driven notifications, PM-only audit log inspection, `DEAD` outbox DLQ replay (`docs/SPEC.md` §12 #13), and removing the single-instance `InMemoryLoginRateLimiter` technical debt.

## Decisions

1. **Task Concurrency & Workflow Transitions (Phase 5a):**
   - `tasks` uses optimistic locking (`@Version` + optional `expectedVersion` in `PATCH /api/v1/tasks/{id}`) returning `409 Conflict` on stale updates.
   - `TaskStatus` enforces workflow transitions (e.g., `DONE -> TODO` is rejected with `409 Conflict`).
   - Assignees must hold an `ACTIVE` `team_memberships` row on the task's team; archived teams reject all task mutations with `409 Conflict`.

2. **Idempotent Outbox-Driven Notifications (Phase 5b):**
   - `NotificationOutboxHandler` consumes `TASK_CREATED`, `TASK_ASSIGNED`, and `TASK_STATUS_CHANGED` from the outbox pipeline (removed from `Phase1DomainOutboxHandler`).
   - `V6__notification_idempotency_and_indexes.sql` adds `outbox_event_id` and a partial unique index `uq_notifications_outbox_user` (`(outbox_event_id, user_id) WHERE outbox_event_id IS NOT NULL`), paired with `ON CONFLICT DO NOTHING` so outbox retries or dual-dispatcher runs never produce duplicate notifications.

3. **PM-Only Audit Viewer & Outbox DLQ Replay (Phase 5b):**
   - `GET /api/v1/admin/audit-logs` is strictly `PM`-only (`403 Forbidden` otherwise) and redacts sensitive metadata keys (`secret`, `password`, `token`, `encrypted_webhook_secret`, `webhookSecret`).
   - `GET /api/v1/admin/outbox/dead`, `GET /api/v1/admin/outbox/dlq/summary`, and `POST /api/v1/admin/outbox/{eventId}/retry` lock the target row `FOR UPDATE`, verify `status = 'DEAD'` (`409` otherwise), reset it to `PENDING` with `attempts = 0`, and record an `OUTBOX_EVENT_RETRIED` audit entry.

4. **Redis-Backed Login Rate Limiter & Bounded In-Process Fallback (Phase 5b Debt Closure):**
   - `RedisLoginRateLimiter` replaces `InMemoryLoginRateLimiter` using an atomic Lua script (`INCR` + conditional `PEXPIRE` on `count == 1` or `PTTL < 0` + `PTTL`) keyed by `SHA-256(clientIp|email)`, enabling multi-instance enforcement and automatic TTL eviction.
   - Client IP resolution in `AuthController` uses `ClientIpResolver#resolveTrusted` gated by `app.security.trusted-proxies` (empty `[]` by default) with right-to-left literal IP chain validation.
   - If Redis throws `DataAccessException`, the limiter logs a warning and falls back to a bounded per-instance in-process sliding window (`MAX_FALLBACK_KEYS = 10_000`) rather than failing completely open, preserving brute-force protection during a Redis outage without locking out legitimate users (consistent with ADR 0004).
