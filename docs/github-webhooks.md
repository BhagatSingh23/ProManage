# GitHub Webhook Setup

Phase 4a-i wires the ingestion path: connection setup, signature verification, dedupe and durable storage. Phase 4a-ii adds routing to team chats, the activity feed, retention and the mapping API. A `ping` is verified and marked `IGNORED`; a supported event on a registered repository is routed to the mapped teams, stored in the feed and (for active teams) posted as a `GITHUB` chat message.

## 1. Create a connection (PM only)

```bash
curl -s -X POST http://127.0.0.1:8080/api/v1/github/connections \
  -H "Authorization: Bearer $PM_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"name":"Acme GitHub","notifyUnassignedRepoEvents":false}'
```

The response contains `connection.id`, `connection.webhookPath` and a `secret`. **The secret is shown only in this response.** Store it in GitHub immediately:

- Payload URL: `https://<your-host>/api/v1/github/webhooks/<connection.id>`
- Content type: `application/json`
- Secret: the value from the response
- SSL verification: enabled
- Events: start with "Send me everything" or select push / pull requests / workflow runs

GitHub sends a `ping` as soon as the webhook is saved. In Phase 4a-i that ping is stored, verified and marked `IGNORED`, which confirms the URL, secret and signature path work.

## 2. Register repositories

```bash
curl -s -X POST http://127.0.0.1:8080/api/v1/github/connections/$CONNECTION_ID/repositories \
  -H "Authorization: Bearer $PM_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"githubRepoId":123456789,"fullName":"acme/backend-api"}'
```

`githubRepoId` is the numeric `repository.id` in the payload, not the name. The full name is display data and can change on rename.

## 3. Map the repository to teams

```bash
curl -s -X PUT http://127.0.0.1:8080/api/v1/github/repositories/$REPOSITORY_ID/mappings/$TEAM_ID \
  -H "Authorization: Bearer $PM_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"eventTypes":["push","pull_request.opened"],"branchPatterns":["main","release/*"],"labels":[]}'
```

- Empty list means "no restriction". `null` is treated as empty.
- `eventTypes` are `push`, `pull_request.opened`, `pull_request.closed`, `pull_request.merged`, `workflow_run.completed` (max 20).
- `branchPatterns` are globs: `*` inside a segment, `**` across segments, `?` for one character. No regular expressions (max 20, max 100 chars each). Branch filters use the pushed branch, the PR **base** branch, or the workflow run's branch.
- `labels` apply only to pull requests. A PR with no labels never matches a label filter, and push/workflow events never match one. Matching is case-insensitive; all configured filters must match.
- A repository can be mapped to many teams. A team can be mapped to many repositories.
- `GET /api/v1/github/repositories/{id}/mappings` lists mappings; `DELETE .../mappings/{teamId}` removes one. Every create, update and delete is audited.

What happens next on a delivery:

| Situation | Result |
|---|---|
| Supported event, repository mapped, active team matches | One `GITHUB` chat message and one feed item per matched team |
| Supported event, mapped team is archived (or its room is read-only) | Feed item only, team status `SKIPPED_TEAM_ARCHIVED`, no chat message |
| Supported event, repository not registered or no mapping matches | Delivery `UNASSIGNED`, one feed item with `teamId: null`, no chat |
| Event type or action not supported (for example `issues`, `pull_request.edited`) | Delivery `IGNORED`, nothing stored in the feed, no chat |

## 4. Local tunnel

GitHub cannot reach `127.0.0.1`, so expose the backend with a tunnel. Pick one:

**ngrok**

```bash
ngrok http 8080
# Forwarding https://<random>.ngrok-free.app -> http://localhost:8080
# Payload URL: https://<random>.ngrok-free.app/api/v1/github/webhooks/<connectionId>
```

**cloudflared**

```bash
cloudflared tunnel --url http://127.0.0.1:8080
# Use the printed https://<random>.trycloudflare.com host in the Payload URL
```

Free tunnel URLs change on restart. Re-point the GitHub webhook after a restart, or use a named tunnel with a stable hostname.

## 5. Test with a signed curl (no GitHub needed)

```bash
CONNECTION_ID='<uuid>'
SECRET='<secret from create or rotate>'
BODY='{"zen":"Keep it logically awesome."}'
SIG="sha256=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //')"

curl -i -X POST "http://127.0.0.1:8080/api/v1/github/webhooks/$CONNECTION_ID" \
  -H 'Content-Type: application/json' \
  -H "X-GitHub-Delivery: $(uuidgen)" \
  -H 'X-GitHub-Event: ping' \
  -H "X-Hub-Signature-256: $SIG" \
  --data-binary "$BODY"
```

Expected: `202` with `{"status":"accepted"}`. Use `printf '%s'` (no trailing newline) or the signature will not match. A push test uses the same pattern with `X-GitHub-Event: push` and a JSON body that contains `repository.id`, `repository.full_name` and `sender.login`.

Check what was stored:

```bash
docker compose -f deploy/docker-compose.yml exec postgres psql -U promanage_migrator -d promanage \
  -c "SELECT delivery_id, event_type, status, received_at FROM github_deliveries ORDER BY received_at DESC LIMIT 5;"
```

## 6. Activity feed

```bash
curl -s "http://127.0.0.1:8080/api/v1/github/feed?limit=50" -H "Authorization: Bearer $TOKEN"
```

- PM: every event in the project by default. `?scope=unassigned` lists only events from repositories with no matching team.
- Member: only events for their active teams. Another team's id returns `404` (the same answer as a missing team). `scope=unassigned` returns `403`.
- Filters: `teamId`, `repositoryId`, `eventType`, `actor` (GitHub login, case-insensitive), `limit` (1-100, default 50), `before` (the `nextCursor` from the previous page).
- Newest first, ordered by event time and then event id. Each item contains the normalized fields, a plain-text `summary`, a trusted `url` built from the repository full name (never the payload `html_url`), the `status` (`DELIVERED`, `UNASSIGNED`, `SKIPPED_TEAM_ARCHIVED`) and the team name.

## 7. Responses

| Status | Meaning |
|---|---|
| `202 accepted` | Delivery stored, or this delivery id is already known (idempotent duplicate) |
| `400` | Missing `X-GitHub-Delivery` / `X-GitHub-Event`, or body is not valid JSON |
| `401` | Uniform rejection: unknown connection, disabled connection, missing signature, bad signature |
| `413` | Body larger than `APP_GITHUB_WEBHOOK_MAX_PAYLOAD_BYTES` (default 5 MB) |
| `415` | Content type is not `application/json` |
| `429` | Per-connection or per-IP rate limit. `Retry-After` is set |

## 8. Rotate the secret

```bash
curl -s -X POST http://127.0.0.1:8080/api/v1/github/connections/$CONNECTION_ID/rotate-secret \
  -H "Authorization: Bearer $PM_TOKEN"
```

The new secret is returned once. **The old secret stops working immediately**, so update the GitHub webhook in the same step. A delivery signed with the old secret gets `401` and is not stored.

## 9. Dedupe, retention and recovery

- Unique key: `(connection_id, delivery_id)`. Replays return `202` and write nothing, including replays after the raw payload has been purged at 90 days.
- Payload retention: 90 days (`APP_GITHUB_PAYLOAD_RETENTION`). Only deliveries that finished routing are purged, so a queued delivery keeps its payload.
- Feed retention: 90 days (`APP_GITHUB_EVENT_RETENTION`) in MongoDB `github_activity_events`.
- Dedupe record retention: 400 days (`APP_GITHUB_DEDUPE_RETENTION`). This is a boundary: after 400 days a replay of the same delivery id can be accepted again.
- The cleanup runs hourly (`APP_GITHUB_RETENTION_CLEANUP_INTERVAL`, initial delay `APP_GITHUB_RETENTION_CLEANUP_INITIAL_DELAY`).
- A recovery sweep re-enqueues a `RECEIVED` delivery when it has no outbox row **or** its outbox event is already `DONE` (`APP_GITHUB_INGEST_SWEEP_INTERVAL`, `APP_GITHUB_INGEST_STALE_TIMEOUT`, default 60 s / 2 min). The second case is how deliveries ingested during Phase 4a-i — before routing existed — are processed now. Re-enqueue is safe: routing is idempotent and a team delivery never creates a second chat message.

## 10. Troubleshooting

| Symptom | Check |
|---|---|
| `401` | Secret in GitHub vs. secret returned by create/rotate; body must be signed raw (no whitespace edits); a rotated connection needs the new secret |
| `401` with a correct-looking secret | Connection status is `DISABLED` (PATCH it back to `ACTIVE`) |
| `413` | Repository payload is large (many commits). Raise `APP_GITHUB_WEBHOOK_MAX_PAYLOAD_BYTES` if needed; do not exceed what the tunnel allows |
| `429` | GitHub burst exceeded the per-connection limit. Raise `APP_GITHUB_RATE_LIMIT_CONNECTION_PER_MINUTE` if legitimate |
| `202` but no chat message | Check the delivery status (`UNASSIGNED` or `IGNORED`), the repository mapping, the filters, and whether the team or its room is archived. `GET /api/v1/github/feed?scope=unassigned` shows unmapped events |
| Startup fails with the encryption key | `APP_GITHUB_SECRET_ENCRYPTION_KEY` must be 32 bytes of base64. A rotated encryption key is not supported yet (key version is stored) |
