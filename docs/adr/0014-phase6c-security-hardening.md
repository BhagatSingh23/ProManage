# ADR 0014: Phase 6c security hardening decisions

Date: 2026-12-10
Status: Accepted (implemented in Phase 6c)

## Context

Before release the service needs an explicit, testable authorization and
transport posture. Several behaviours were implicit: CORS was neither allowed
nor denied on purpose, the chat socket accepted any browser origin, only login
was rate limited, and the production profile had no fail-fast checks.

## Decisions

1. **CORS is closed by default.** No `CorsConfigurationSource` is registered, so
   the service sends no `Access-Control-Allow-Origin` header. The Flutter desktop
   and mobile clients are not browsers and do not need CORS. A future web client
   must add an explicit allowlist and an ADR.
2. **WebSocket origin policy.** Native clients send no `Origin` header and are
   accepted; authentication still happens with the single-use ticket. Browser
   handshakes must match `APP_WS_ALLOWED_ORIGINS` (comma separated, `*` wildcard
   allowed). The list is empty by default, which rejects every browser origin.
   Rejecting at handshake avoids allocating a session for untrusted pages.
3. **Endpoint rate limits.** `ApiRateLimiter` uses the same atomic Redis Lua
   pattern as the login limiter and has a bounded in-process fallback. Limits
   exist for `activate`, `password-reset-request` (IP plus email),
   `password-reset-confirm`, `refresh`, `ws-ticket`, `chat-search` and
   `attachment-presign`. The fail-open decision from ADR 0010 applies to all of
   them: if Redis is unavailable the request is served, and the fallback keeps a
   maximum of 10,000 buckets.
4. **Production fail-fast.** The `prod` profile refuses to start with a blank
   secret, a dev default value, a JWT secret shorter than 32 bytes, or MinIO
   credentials missing while storage is enabled. The check covers JWT, the GitHub
   encryption key, database, Flyway, Redis, MongoDB and MinIO credentials.
5. **Security headers.** Every response carries
   `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`,
   `Referrer-Policy: no-referrer` and HSTS (one year, includeSubDomains).
   HSTS is safe behind the documented TLS proxy and ignored on plain HTTP.
6. **Authorization matrix.** `AuthorizationMatrixIT` enumerates every REST
   mapping from `RequestMappingHandlerMapping` and requires a row in
   `authorization-matrix.tsv`. A new endpoint without a declared expectation
   fails the build. The public route set is also asserted against an explicit
   list in the test.
7. **Actuator and API docs.** Only `health`, `health/liveness` and
   `health/readiness` are public; other actuator endpoints require PM. Springdoc
   and Swagger UI stay off outside the `dev` profile and are off in `prod`.

## Consequences

- A web client needs a configuration change before it can use the API.
- Rate limits use Redis keys, so a Redis outage weakens (but does not remove)
  the limits. This matches the documented login behaviour.
- New endpoints must touch the matrix file, which is intended friction.

## Redis Production Container Capabilities (`docker-compose.prod.yml`)

`redis:7.4.9-alpine` uses `cap_drop: [ALL]` in `deploy/docker-compose.prod.yml` and adds only `[CHOWN, DAC_OVERRIDE, FOWNER, SETGID, SETUID]` because the official Redis Alpine entrypoint starts as `root` to `chown` `/data/appendonlydir` on a fresh named volume before dropping privileges to `redis` via `su-exec`.
