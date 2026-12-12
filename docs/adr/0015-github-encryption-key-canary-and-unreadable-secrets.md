# ADR 0015: GitHub Encryption Key Canary and Unreadable-Secret Handling

Date: 2026-12-11
Updated: 2026-12-12
Status: Accepted (supersedes the fail-fast part of the first version)

## Context

`APP_GITHUB_SECRET_ENCRYPTION_KEY` encrypts per-connection GitHub webhook secrets (`github_connections.secret_ciphertext`). If a backup is restored with the wrong key or the key is rotated without re-encrypting existing rows, `GithubSecretCipher.decrypt(...)` throws `IllegalStateException` (wrapping `AEADBadTagException`), which previously surfaced as `500 Internal Server Error` on webhook ingest and had no startup check.

The first version failed startup in the `prod` profile on a canary mismatch. That makes one broken integration stop every other feature: tasks, chat, notifications and the dashboard cannot start either, even though they do not use the key.

## Decisions

1. **Startup Canary (`github_encryption_canary`, `GithubKeyCanaryChecker`):**
   - On first startup, the backend encrypts a fixed canary string (`promanage-github-key-canary-v1`) into `github_encryption_canary (id = 1)`.
   - On subsequent startups, `GithubKeyCanaryChecker` decrypts the canary. If decryption fails:
     - **Degrade mode (default, all profiles):** log exactly one clear `ERROR` (no stack trace), call `GithubConnectionService.markAllSecretsUnreadable()` so every connection with a readable secret gets `secret_unreadable = true`, and let the application finish starting. If the marking write fails, log that too and still start.
     - **Strict mode (`APP_GITHUB_KEY_MISMATCH_STRICT=true`):** fail startup with an `IllegalStateException` that names the setting. This is opt-in, for deployments that prefer a hard stop over a partial outage.
2. **Webhook Ingest & PM Visibility (`secret_unreadable`):**
   - `GithubWebhookController` catches `IllegalStateException` from `GithubSecretCipher.decrypt(...)`, marks `github_connections.secret_unreadable = true` in a `REQUIRES_NEW` transaction, logs **once** per connection (no stack trace), and returns the uniform `401 Unauthorized` problem+json response (`github-webhook-unauthorized`) — never `500`.
   - `ConnectionResponse` exposes `secretUnreadable` to the PM. The Flutter GitHub Configuration tab shows a red banner naming the affected connections, and each affected connection card says `secret unreadable`.
   - `POST /api/v1/github/connections/{id}/rotate-secret` clears `secret_unreadable = false` and restores webhook ingest.

## Consequences

- A wrong key cannot stop the whole system. The blast radius is GitHub ingestion only: webhooks answer `401`, the PM sees the banner, and every other feature keeps working.
- The state is visible, not silent: one startup error line, a persisted flag per connection, and a UI banner. Rotating a connection secret or restoring the original key recovers it.
- Operators who want the old fail-fast behaviour set `APP_GITHUB_KEY_MISMATCH_STRICT=true`.
- The recovery procedure is in `docs/RUNBOOK.md` section 12.
- Tests: `GithubKeyCanaryCheckerTest` covers degrade mode, strict mode, a matching key, and a failure to mark connections. `GithubWebhookIngestIT` keeps the unreadable-secret and rotation coverage.
