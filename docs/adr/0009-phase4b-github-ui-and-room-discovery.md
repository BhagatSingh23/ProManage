# ADR 0009 — Phase 4b GitHub UI and chat room discovery

Status: Accepted (2026-12-09)

## Context

Phase 4a-i and 4a-ii delivered the GitHub backend (connections, webhook ingestion, routing, `GITHUB` chat messages, activity feed, retention). Phase 4b closes the client gap and the Step A defects found in the Phase 3c review:

1. A user added to a team while a WebSocket session is open never learned about the new room; nothing pushed room membership changes.
2. A client that connects after joining teams only knew the rooms it had fetched; unread `message.new` frames for other rooms were not delivered until the user opened them.
3. `room.sync` had no documented per-request bound, so a large room list could produce an unbounded frame.
4. The Chats screen carried a "Refresh chats" action that duplicated what the socket should do.

## Decisions

### Server → client room discovery

- New control event `ROOM_ADDED` (Redis pub/sub) published by `ChatCacheService` after the reconciler commits, carrying `userId` and `roomId`. Chat sessions translate it into a `room.added` frame (no `msgId`, mirroring other control frames).
- Existing sessions are included in the fan-out even before they subscribe to a room, so a freshly authenticated session sees the event.
- Session heartbeats and `pong` frames now carry `knownRooms` (the rooms the session has an active subscription for), capped at 100 ids to keep the frame bounded.

### Client behaviour

- On `auth.ok` the client loads the room list and sends `room.sync` for every room in chunks of at most 20 rooms per frame, using `latestSeq` as `afterSeq`.
- On `room.added` the client refetches the room list and syncs the new room.
- A heartbeat that names a room the client does not know triggers one refetch, throttled to one per 30 seconds, to cover missed `room.added` frames.
- The manual "Refresh chats" action is removed; the socket plus app-resume sync are the only refresh paths.

### Server bound

`room.sync` accepts at most 20 rooms per frame; more returns `400 INVALID_PAYLOAD`. The client chunk size matches this limit.

### GitHub UI

- Route `/github` renders the real screen: an Activity tab for every authenticated user and a Configuration tab for the PM only. The backend stays authoritative; the hidden tab is a guard rail, not an authorization boundary.
- Activity: team filter, event-type filter, PM-only `UNASSIGNED` scope, cursor pagination ("Load more"), pull-to-refresh, loading/empty/error states.
- Configuration: connection list with create (secret shown once), rotate, enable/disable, delete, repository registration, and per-repository team mappings with event-type, branch-glob and label filters validated in the client before the request.
- The application has no URL launcher dependency and Phase 4b does not add one. A `GITHUB` chat message renders as a plain-text metadata bubble; an `https://github.com/...` URL is offered as a copy-to-clipboard action instead of an open action.

## Consequences

- Unread counts stay correct after a user joins a team mid-session without a manual refresh.
- The room discovery path adds one refetch per new room and at most one per heartbeat window, so failure modes degrade to a refetch rather than a storm.
- Any future client must respect the 20-room `room.sync` cap.
- The `GITHUB` link stays a copy action until a URL launcher is added deliberately.
