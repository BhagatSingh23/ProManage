# ADR 0001: Phase 1 Foundation Auth, Outbox, and Security Decisions

- **Status:** Accepted
- **Date:** 2026-12-09
- **Context:** Phase 1 implements the monorepo skeleton, Docker Compose stack, Flyway baseline schema, authentication lifecycle, initial project creation, and least-privilege database roles as defined in `docs/SPEC.md`.

## Decisions

1. **Env-Seeded PM Bootstrap (Email Only, No Password in Env)**
   - Instead of a public setup endpoint or storing an initial password in `.env`, `BootstrapPmInitializer` reads `BOOTSTRAP_PM_EMAIL` (and optional `BOOTSTRAP_PM_FULL_NAME`), creates a `PENDING_ACTIVATION` `PM` user if none exists, and enqueues a `USER_ACTIVATION_EMAIL` outbox event. The PM activates via the standard single-use activation flow.

2. **Single-Use Token Columns & Token Generation at Send Time**
   - Activation and password-reset token hashes (`SHA-256`) and expirations live on `users` (one outstanding token per purpose, single-use).
   - Invite and password-reset requests enqueue outbox events whose JSON payload contains only `userId`. `UserEmailOutboxHandler` generates the raw token at send time, persists its hash/expiry atomically with SMTP delivery, and avoids ever storing raw secrets or tokens in `outbox_events`.

3. **Minimal Postgres `SKIP LOCKED` Outbox Dispatcher Behind Interfaces (Phase 1)**
   - SPEC §2 targets Redis Streams for async fan-out in Phase 2+. For Phase 1 (before Redis integration), `OutboxPublisher` and `OutboxDispatcher` interfaces are backed by a Postgres `FOR UPDATE SKIP LOCKED` dispatcher (`PostgresOutboxDispatcher`) with exponential backoff + jitter, `DEAD` transition after `max_attempts`, and stale `PROCESSING` lock reclaim. Callers remain decoupled for Phase 2's Redis Streams integration.

4. **Refresh Token Rotation, 10-Second Grace Window, and Session Revocation**
   - Refresh tokens are opaque, `SHA-256` hashed, and rotated with `PESSIMISTIC_WRITE` row locking.
   - Replaying an already-used token within 10 seconds of `used_at` rejects the duplicate request (`401`) **without** revoking the token family (preventing accidental logout on concurrent client retries). Replaying after 10 seconds revokes the entire `family_id` (`REUSE_DETECTED`).
   - Password reset confirmation and user suspension revoke all active refresh tokens for the user.

5. **Per-Request User Status Check, Uniform Login Errors, and Rate Limiting**
   - `JwtAuthenticationFilter` checks `users.status == ACTIVE` in Postgres on every authenticated request so suspended users lose access immediately rather than waiting for the 15-minute JWT to expire.
   - `POST /api/v1/auth/login` uses constant-time dummy verification for missing/inactive accounts, returns a uniform `401` error, and enforces an in-memory sliding-window rate limit (`429` with `Retry-After`).
   - `POST /api/v1/auth/password-reset/request` always returns `202 Accepted`.

6. **Project Creation & EMPLOYEE-Only Invites**
   - `POST /api/v1/projects` is restricted to `PM`, assigns the caller as the project's PM, creates the PM's `employees` and `project_memberships` rows atomically, and returns `409 Conflict` if a project already exists.
   - `POST /api/v1/users/invite` is `PM`-only, creates `EMPLOYEE` accounts exclusively, and returns `409 Conflict` until a project exists.

7. **Least-Privilege DB Roles & Immutable Audit Logs**
   - Flyway migrations run as `promanage_migrator`, while the runtime datasource connects as `promanage_app`.
   - `audit_logs` foreign keys use `ON DELETE RESTRICT` (no `SET NULL`), `promanage_app` only receives `SELECT, INSERT` privileges on `audit_logs`, and a `BEFORE UPDATE OR DELETE` trigger blocks mutations for all roles.

8. **HS256 JWT Secret Validation, Actuator & OpenAPI Scoping**
   - HS256 JWT requires a secret of at least 32 UTF-8 bytes; startup fails outside `dev` if missing or shorter.
   - `/actuator/health/readiness` checks Postgres (`db`) only in Phase 1; non-health actuator endpoints require `PM` role.
   - `springdoc` OpenAPI / Swagger UI is enabled in the `dev` profile only.
