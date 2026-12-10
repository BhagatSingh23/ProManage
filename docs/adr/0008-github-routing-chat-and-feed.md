# ADR 0008: GitHub Event Routing, Idempotent Team Chat Delivery and Activity Feed

- **Status:** Accepted
- **Date:** 2026-12-09
- **Phase:** 4a-ii
- **Context:** ADR 0007 stores every verified delivery as `RECEIVED` plus one `GITHUB_DELIVERY_RECEIVED` outbox event. This ADR adds routing to teams, the `GITHUB` chat message, the activity feed, retention, and the recovery of deliveries that were ingested before routing existed.

## Decisions

1. **Two outbox stages.** The ingest event routes one delivery (`GITHUB_DELIVERY_RECEIVED`). Routing writes one `github_delivery_team_status` row and one `GITHUB_TEAM_DELIVERY` outbox event per selected team, in one Postgres transaction. Team delivery is separate work, so a slow or failing chat room never blocks another team and retries stay per team.
2. **Per-team unique row is the lock.** `(delivery_id, team_id)` is unique; the status row is inserted with `ON CONFLICT DO NOTHING` and the outbox event is enqueued only when the insert actually created a row. Two concurrent routing attempts therefore enqueue exactly one team delivery.
3. **Deterministic message id, lookup before sequence.** The chat message id is `UUID.nameUUIDFromBytes("github:" + deliveryId + ":" + teamId)`. The service looks the id up first and returns the existing message on a retry; only a real insert allocates a room sequence number. A unique index on `messageId` closes the concurrent race, where the loser re-reads the winner. Every retry after `DELIVERED`, `DEAD` or `SKIPPED_TEAM_ARCHIVED` is a no-op.
4. **Sender type `GITHUB`.** GitHub messages are not `USER` or `SYSTEM` messages: they have `senderUserId = null`, a snapshot name (linked employee's full name, else the GitHub login), structured `github` metadata, and they count toward unread. System messages do not count.
5. **Feed document per delivery and team.** `github_activity_events` uses the deterministic `eventId = github:<deliveryId>[:<teamId>]`, so retries insert nothing new. Unmapped repositories and mappings that match no team produce one document with `teamId: null` and status `UNASSIGNED`; PMs can list those with `scope=unassigned`. Archived teams produce `SKIPPED_TEAM_ARCHIVED` documents and no chat message.
6. **Filter semantics.** All configured filters must match. Event types are an allow-list. Branch globs are matched by a segment matcher (`*`, `**`, `?`) with no regex engine, so a hostile pattern cannot backtrack. Branch filters use the pushed branch, the PR base branch, or the workflow run branch. Label filters apply only to pull requests; a PR with no labels never matches, and push/workflow events never match a label filter.
7. **Feed scoping.** PM sees every event, including unassigned ones. A member sees only active teams they belong to. A foreign or missing `teamId` returns the same `404`, so team existence is not revealed. `scope=unassigned` is PM-only (`403`). Cursors are opaque `occurredAt|eventId` pairs, validated before use (`400`).
8. **Recovery includes finished outbox events.** The sweep now re-enqueues a `RECEIVED` delivery when it has no outbox row **or** its outbox event is `DONE`. This is the path that routes deliveries ingested during 4a-i. Because handlers always end in a terminal delivery status (`ROUTED`, `UNASSIGNED`, `IGNORED`, `DEAD`) and routing is idempotent, the sweep cannot loop.
9. **Failure accounting in its own transaction.** The outbox executor rolls back the handler transaction on failure. The attempt counter and `FAILED`/`DEAD` status are therefore written by a `REQUIRES_NEW` recorder, otherwise the status would stay `PENDING` and the attempt would be lost.
10. **Retention.** Payloads are nulled at 90 days only for deliveries that finished routing (a queued delivery keeps its payload). Feed documents expire at 90 days. Dedupe rows expire at 400 days. The job runs hourly and is disabled in the test profile like the other sweeps.
11. **Mapping API is PM-only and audited.** `PUT /repositories/{id}/mappings/{teamId}` creates or replaces, `GET` lists, `DELETE` removes. Event types, glob syntax, list sizes and label length are validated; invalid input is `400`. Every change is audited against the repository id.

## Consequences

- Chat delivery and feed storage are at-least-once with idempotent effects, not exactly-once.
- A team whose chat room is missing keeps retrying until the outbox gives up (`DEAD`); other teams are unaffected. A team archived between routing and delivery is stored as skipped, not retried.
- Unassigned events are visible to PMs only; members never see events from repositories that are not mapped to one of their teams.
- `repository_team_mappings` has no unarchive coupling: mapping to an archived team is allowed and events for it are stored as skipped.
