# ADR 0004: Phase 2b Sharded Redis Streams Outbox, Shard Leases, Sweeper, and Cleanup

- **Status:** Accepted
- **Date:** 2026-12-09
- **Context:** Phase 1 used a Postgres `FOR UPDATE SKIP LOCKED` dispatcher (`PostgresOutboxDispatcher`) behind `OutboxPublisher` / `OutboxDispatcher`. Phase 2b migrates the default async outbox backbone to sharded Redis Streams (`app.outbox.dispatcher=redis`) while preserving `PostgresOutboxDispatcher` via configuration switch (`app.outbox.dispatcher=postgres`).

## Decisions

1. **Sharded Redis Streams & Ordered Per-Partition Publishing (`seq BIGSERIAL`)**
   - `outbox_events` carries `seq BIGSERIAL` so events can be ordered strictly in insertion order.
   - `RedisOutboxRelay` partitions events deterministically by `Math.floorMod(partitionKey.hashCode(), shardCount)` across `promanage:outbox:shard:<0..N-1>` (default `8` shards).
   - To guarantee strict per-partition ordering even across concurrent relay instances, `RedisOutboxRelay` only claims head-of-line rows where no earlier (`prev.seq < o.seq`) row for the same `partition_key` is still `PENDING`, `PROCESSING`, or `FAILED`, locking with `FOR UPDATE OF o SKIP LOCKED`, publishing to Redis via `XADD`, and transitioning the row to `PUBLISHED` (`published_at = now`).
   - **Best-effort ordering & state-based consumers:** `seq` is assigned at `INSERT` time (not transaction commit order), and a retrying `FAILED` event (or an unblocked partition while a prior event is delayed) can be overtaken across commits or retries. Therefore, ordering is best-effort and **Phase 3 consumers/reconcilers must be state-based** (reconciling desired state from Postgres rather than relying on event-replay order).

2. **Single Active Consumer per Shard via Redis Lease, Stable Consumer Names, & `XAUTOCLAIM` After Lease Expiry**
   - `RedisStreamConsumer` uses a stable consumer name (`app.outbox.redis.consumer-name` / `HOSTNAME`, defaulting to `worker-1`) so container restarts reuse their existing consumer identity rather than leaking dead consumers, and periodically deletes idle consumers with `pending == 0` via `XGROUP DELCONSUMER`.
   - `RedisStreamConsumer` acquires/renews an atomic Lua lease (`SET ... PX leaseTtl NX` / `PEXPIRE`) per shard (`promanage:outbox:shard:lease:<shard>`) before touching a shard's stream.
   - Only the active lease holder may call `XAUTOCLAIM` (with `minIdle = leaseTtl`) and `XREADGROUP`, ensuring idle PEL messages from a crashed worker are reclaimed only after the worker's lease expires.

3. **Idempotent Execution, Backoff Retries, DLQ, Sweeper, and Cleanup**
   - Inside a single Postgres transaction, `RedisStreamConsumer` inserts `(event_id, consumer_group)` into `processed_events` (`ON CONFLICT DO NOTHING`), invokes the `OutboxEventHandler` only if inserted, and updates `outbox_events` to `DONE` before calling `XACK`.
   - On handler failure, `attempts` is incremented: below `max_attempts`, the row is set to `FAILED` with exponential backoff + jitter (`next_attempt_at`) and `XACK`ed so the relay re-publishes when due; at `max_attempts`, the payload and error metadata are written to `promanage:outbox:dlq`, `outbox_events.status` is set to `DEAD`, and the shard message is `XACK`ed.
   - `PublishedOutboxSweeper` resets rows stuck in `PUBLISHED` beyond `published-stale-timeout` back to `PENDING`.
   - `ProcessedEventsCleanupJob` prunes `processed_events` rows older than `processed-events-retention` (default `7d`).
   - Redis runs with AOF persistence (`--appendonly yes`) in Compose.

4. **Readiness Probe Scope & Fail-Fast Redis Timeout**
   - `/actuator/health/readiness` monitors both `db` and `redis` (`management.endpoint.health.group.readiness.include: ${READINESS_INCLUDE:db,redis}`), so if Redis stops, readiness flips to `503 DOWN` while Postgres HTTP writes continue storing `PENDING` outbox rows durably until Redis recovers.
   - `show-details: when_authorized` (`roles: PM`) exposes status-only `UP`/`DOWN` unauthenticated and detailed `db`/`redis` component status to an authenticated `PM`.
   - When switching back to Postgres-only dispatching (`OUTBOX_DISPATCHER=postgres`) in an environment without Redis, set `READINESS_INCLUDE=db`.
   - `spring.data.redis.timeout` and `connect-timeout` are set to `2s` (instead of Lettuce's `60s` default) so readiness checks fail fast within Compose's `5s` healthcheck timeout when Redis is unreachable.
   - In `deploy/docker-compose.yml`, the `backend` container `healthcheck` uses `/actuator/health/liveness` rather than `/actuator/health/readiness` so the backend container remains `healthy` (serving Postgres traffic and persisting `PENDING` outbox rows) even if Redis is temporarily stopped or restarting.
