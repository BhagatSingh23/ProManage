# ProManage Runbook

Operational procedures for the Docker Compose deployment. Commands assume the
repository root and `deploy/` for compose files.

## 1. Start and stop

Development stack:

```bash
cd deploy
cp .env.example .env
docker compose up -d --build --wait
docker compose ps
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
```

Production stack:

```bash
cd deploy
cp .env.prod.example .env.prod     # fill in every secret
docker compose -f docker-compose.prod.yml --env-file .env.prod up -d --build --wait
docker compose -f docker-compose.prod.yml --env-file .env.prod ps
```

Stop without deleting data: `docker compose ... down`.
Delete all data: `docker compose ... down -v` (irreversible).

The backend starts only when Postgres, MongoDB, Redis and MinIO are healthy.
`/actuator/health/readiness` returns `503` until `db`, `redis` and `mongo` are up
(`READINESS_INCLUDE` adds or removes checks).

## 2. Upgrade

1. Back up (section 3).
2. `docker compose ... pull` (or `build`) for the new images.
3. `docker compose ... up -d --wait`.
4. Watch logs: `docker compose ... logs -f backend`.
5. Confirm readiness and that `/actuator/info` reports the expected version.

Flyway runs on startup. **Applied migrations are immutable.** Never edit a
`V*.sql` file that has run in an environment; add `V{n+1}__description.sql`.

## 3. Backup and restore

```bash
./deploy/scripts/backup.sh /var/backups/promanage/$(date -u +%Y%m%dT%H%M%SZ)
```

The script writes `postgres.dump` (`pg_dump -Fc`), `mongo.archive.gz`
(`mongodump --archive --gzip`), `redis-data.tar.gz` (AOF directory) and
`minio-data.tar.gz` (object store volume).

Restore (the stack must be running; the script stops backend, Redis and MinIO
while data is replaced):

```bash
./deploy/scripts/restore.sh /var/backups/promanage/2026-12-10T10-00-00Z
```

After a restore, check readiness, log in, open a chat room and download one
attachment.

Redis uses AOF (`appendonly yes`). Copying the AOF directory while Redis runs is
not atomic; the script archives the volume, which is consistent enough for a
disaster restore but is not a point-in-time snapshot. For strict consistency stop
Redis first.

## 4. Secret rotation

| Secret | Procedure |
| --- | --- |
| `JWT_SECRET` | There is no overlap window: every access token becomes invalid, and users sign in again. Refresh tokens are opaque and stored hashed, so they keep working. Plan a maintenance window, update the env file, then `up -d`. |
| `APP_GITHUB_SECRET_ENCRYPTION_KEY` | **Not currently rotatable in place.** Existing webhook secrets are encrypted with the current key; a new key makes them undecryptable. The safe procedure is to create new connections (or rotate each connection secret with the old key still active), then switch the key. Prefer rotating each connection's webhook secret through the UI instead of rotating the key. If the key is already lost, follow section 12. |
| Connection webhook secret | PM UI: Configuration -> Rotate secret. GitHub must then be updated with the new secret. The old secret stops working immediately. |
| Database, Redis, MongoDB, MinIO passwords | Change in the service, then update `.env.prod`, then `up -d`. Postgres: `ALTER ROLE ... PASSWORD`. MongoDB: `db.changeUserPassword`. |
| `BOOTSTRAP_PM_EMAIL` | Leave empty after the first start; it only seeds a new database. |

JWT rotation with an overlap window (accepting the previous key) is **not
implemented**. This is a known limitation.

## 5. Replaying outbox work

Normal case: the admin console in the app (Settings -> DLQ console, PM only)
lists `DEAD` events and offers retry. Retry is idempotent and returns `409` if
another retry is in progress.

Manual fallback:

```bash
# Inspect dead events
docker compose exec postgres psql -U promanage_migrator -d promanage \
  -c "select id, event_type, attempts, last_error, created_at from outbox_events where status = 'DEAD' order by created_at;"

# Return one event to the dispatcher
docker compose exec postgres psql -U promanage_migrator -d promanage \
  -c "update outbox_events set status = 'PENDING', attempts = 0, next_attempt_at = now() where id = '<uuid>';"
```

Redis dispatcher DLQ stream:

```bash
docker compose exec redis redis-cli -a "$REDIS_PASSWORD" XLEN promanage:outbox:dlq
docker compose exec redis redis-cli -a "$REDIS_PASSWORD" XRANGE promanage:outbox:dlq - + COUNT 5
```

Every handler must be idempotent, so replaying is safe. If an event fails again,
it returns to `DEAD` after the configured attempts and backoff.

## 6. Diagnosing readiness failures

```bash
curl -s http://127.0.0.1:8080/actuator/health/readiness | python3 -m json.tool
docker compose ps
docker compose logs --tail=200 backend
```

| Symptom | Likely cause | Check |
| --- | --- | --- |
| `db` DOWN | Postgres not accepting connections, wrong password, or migrations failed | `docker compose logs postgres`; look for Flyway errors in the backend log |
| `redis` DOWN | Wrong `REDIS_PASSWORD` or AOF corrupt | `docker compose exec redis redis-cli -a ... ping` |
| `mongo` DOWN | App user missing or auth source wrong | `docker compose logs mongo` |
| Startup exits with "must be configured outside the 'dev' profile" | production fail-fast | set the named env var |
| Startup exits with "development default value" | dev secret in prod | replace the secret |

## 7. What happens when a dependency is down

| Dependency | Behaviour |
| --- | --- |
| Postgres | Requests requiring data fail with `500`; readiness fails; the service stays running and recovers when Postgres returns. |
| Redis | Login and endpoint rate limits fall back to a bounded in-process limiter (fail-open, ADR 0010). WebSocket tickets cannot be issued or consumed, so chat sockets fail to authenticate. Outbox dispatch (Redis dispatcher) stops and resumes from the stream. |
| MongoDB | Chat, search, attachments and the GitHub feed fail; readiness fails. Postgres features (tasks, teams, notifications) keep working. |
| MinIO | Attachment upload and download fail; chat text still works. Orphan cleanup retries later. |
| Mail | Activation and reset emails are queued by the outbox and retried with backoff. |

## 8. Logs and metrics

- Logs are structured JSON on stdout. Each line carries `correlationId`; the same
  value is returned in the `X-Correlation-Id` response header.
- `docker compose logs backend`, `postgres`, `redis`, `mongo`, `minio`.
- Metrics (Micrometer, `/actuator/metrics`, PM only): `promanage.outbox.*`
  (published, failed, dead, lag), `promanage.chat.ws.connections`,
  `promanage.github.ingest.*`. Health is public; everything else needs a PM token.

## 9. TLS proxy

`deploy/Caddyfile.example` terminates TLS, sets HSTS and proxies
`127.0.0.1:8080`. The backend trusts forwarded headers only through
`app.security.trusted-proxies`, which must list the proxy address.

## 10. Common tasks

```bash
# Follow backend logs
docker compose logs -f backend

# Open a database shell
docker compose exec postgres psql -U promanage_migrator -d promanage

# Check websocket health
curl -s -o /dev/null -w '%{http_code}\n' -H 'Connection: Upgrade' -H 'Upgrade: websocket' \
  -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' \
  http://127.0.0.1:8080/ws/chat
```

## Secret Backup & Key Loss Impact

- **`APP_GITHUB_SECRET_ENCRYPTION_KEY`:** Must be backed up separately from database dumps (e.g. in your secrets manager). It is required on restore to decrypt `github_connections.secret_ciphertext`. A restore with the wrong key does not stop the application; it marks the GitHub connections unreadable. See section 12.
- **`JWT_SECRET`:** Losing or rotating `JWT_SECRET` invalidates all currently issued access tokens and refresh sessions immediately; all users must sign in again.

## 11. Performance load probe

The final five-minute probe run is stored with all samples and the summary in
[`docs/perf/2026-12-11-load.txt`](perf/2026-12-11-load.txt). Result: `PASS`
(120 WebSocket users, 50 msg/s, 100 webhooks/min, concurrent REST, 5 minutes).

Rerun on a live Compose stack from the repository root:

```bash
# 1. Start the stack with the probe overrides (development stack only)
cd deploy
APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS=1000 \
APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX=1000 \
APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX=1000 \
docker compose up -d --wait
cd ..

# 2. Run the probe (writes samples and a summary to stdout)
python3 scripts/perf-load.py | tee /tmp/perf-load-$(date -u +%Y%m%d).log
```

Why the overrides are needed: the probe creates 200 employees and activates and
connects 120 users from one IP, which is far above the production limits. The
overrides raise only these limits for this stack:

| Env var | Production default | Probe value |
| --- | --- | --- |
| `APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS` | 10 per minute | 1000 |
| `APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX` | 20 per hour | 1000 |
| `APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX` | 30 per minute | 1000 |

**Never set these in production.** They remove the brute-force and abuse
protection. The `prod` profile refuses to start when the login limit is above
100, activation above 1000, ws-ticket above 600, or chat above 600 messages per
minute (`ProductionConfigValidator`).

The probe fails (non-zero exit) on any lost or duplicate message, connect or
auth failure, WebSocket error frame, or DLQ growth. Do not edit the probe to
ignore an error; fix the cause.

## 12. Encryption key lost (GitHub secrets unreadable)

Symptom: the backend log has one line `APP_GITHUB_SECRET_ENCRYPTION_KEY cannot
decrypt the stored GitHub canary`, the application still starts, and the GitHub
Configuration tab shows the red banner `GitHub secrets cannot be read`. GitHub
webhooks return `401` and no GitHub events reach chat or the feed.

The default mode degrades: one clear error is logged, every GitHub connection is
marked `secret_unreadable`, and all other features keep running (tasks, chat,
notifications, dashboard).

Recovery steps:

1. Find the original key in your secrets manager or backup. Put it back in the
   env file and restart. The connections become readable again on the next
   webhook; restart also clears the canary error.
2. If the original key is gone, rotate each connection secret: PM UI -> GitHub
   -> Configuration -> select the connection -> Rotate secret. Then update the
   webhook secret in GitHub. Rotation clears `secret_unreadable` for that
   connection.
3. Confirm the banner is gone and one signed webhook returns `202`.
4. Record the new key in the secrets manager, separate from database dumps.

Optional strict mode: set `APP_GITHUB_KEY_MISMATCH_STRICT=true` to make a canary
mismatch stop startup with an error instead. Use it only when a full stop is
preferred over a partial outage. The default is `false`.

## First Day in Production

1. **Verify Secrets & Config:** Confirm `.env.prod` has unique 32+ byte `JWT_SECRET`, base64 32-byte `APP_GITHUB_SECRET_ENCRYPTION_KEY`, and `APP_WS_ALLOWED_ORIGINS` set to your HTTPS origin.
2. **Start & Check Readiness:** Run `docker compose -f deploy/docker-compose.prod.yml --env-file .env.prod up -d --wait` and verify `GET /actuator/health/readiness` returns `200` (`db`, `redis`, `mongo`, `minio` all `UP`).
3. **Activate Bootstrap PM:** Retrieve the one-time activation token from your SMTP/mail log for `BOOTSTRAP_PM_EMAIL`, call `POST /api/v1/auth/activate`, and sign in as PM.
4. **Create Project & Smoke Test:** Create the project (`POST /api/v1/projects`), invite a test employee, create a team, and verify WebSocket chat + GitHub webhook delivery.
5. **Enable Backups:** Schedule `deploy/scripts/backup.sh` and store `APP_GITHUB_SECRET_ENCRYPTION_KEY` in your secrets manager separately from database dumps.
