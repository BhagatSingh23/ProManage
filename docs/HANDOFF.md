# ProManage Handoff

## Current Status

- **Completed:** Phases 1–5, 3d, 6a, 6b, 6c, the **Stage A–D Final Closure** (all functional gaps F1–F14 closed, cold-cache `GET /chats` unread batching, SPEC-scale Compose load probe, query `EXPLAIN` checks, bundled IT splits), and the 2026-12-12 **ops hardening** (stored load evidence, production rate-limit guard, GitHub key canary degrade mode).
- **Database Migrations:** Flyway `V1`–`V8` (`V8__stage_b_tasks_notifications_and_indexes.sql`), MongoDB migrations `001`–`003`. Applied migrations `V1`–`V7` were never modified.
- **Authorization Matrix:** `backend/src/test/resources/authorization-matrix.tsv` has **73** rows matching all **73** discovered Spring MVC endpoints (including `/api/v1/auth/change-password`, `/api/v1/auth/logout-all`, `/api/v1/ws/ticket`, `/api/v1/github/webhooks/{connectionId}`). `/ws/chat` is covered by `WsOriginHandshakeInterceptorTest` & `ChatWebSocketIT`.

## Verified Results (Latest Run)

- **Backend (Redis dispatcher):** `TESTCONTAINERS_RYUK_DISABLED=true mvn -B clean verify -Dapi.version=1.44` → `Tests run: 244, Failures: 0, Errors: 0, Skipped: 0`, `BUILD SUCCESS`.
- **Backend (Postgres dispatcher):** same command with `-Dapp.outbox.dispatcher=postgres` → `Tests run: 244, Failures: 0, Errors: 0, Skipped: 8`, `BUILD SUCCESS`.
- **Flutter:** `flutter analyze` → `No issues found!`; `flutter test` → `118` tests passed; `flutter build macos --release` → `48.4MB`.
- **Prod Compose & Backup/Restore:** `deploy/docker-compose.prod.yml` verified healthy with only `127.0.0.1:8080` published; `deploy/scripts/backup.sh` and `restore.sh` verified full round trip including MinIO attachment payload.
- **SPEC-Scale Compose Load Probe:** `scripts/perf-load.py` against 200 employees / 30 teams / 60 tasks / 36 rooms (`Apple M3, 8 cores, 8 GB`): `GET /chats` p50=26.2ms / p95=64.1ms, `GET /tasks` p50=15.2ms / p95=31.7ms, `POST webhook` p50=7.9ms / p95=32.2ms (100/100 202), `outbox_events` 614/614 `DONE`.
- **Stage 4a Closure + Performance Harness (2026-12-11):** `scripts/perf-load.py` corrected (see below) and run against live Compose with the full workload: 120 WebSocket users, 50 msg/s, 100 webhooks/min, concurrent REST, 5 minutes. Result `PASS`, exit 0: `ready=120 connect_failures=0 auth_failures=0 sync_failures=0`, `sent=15000 acks=15000`, `delivered=60000 expected=60000 lost=0 duplicates=0 error_frames={}`, fan-out p50=5.5ms / p95=16.4ms / p99=178.3ms / max=1668.4ms, outbox lag max 2.075s, `dlq_count_max=0`, webhooks 500/0, REST 1352/0. Host `Apple M3, 8 cores, 8 GB`; Docker VM 8 CPUs / 3.825 GiB. Peaks: backend 840.4 MiB / 129.7%, mongo 247.5 MiB, postgres 95.8 MiB, redis 20.6 MiB. Raw log: `docs/perf/2026-12-11-load.txt`.
- **Ops hardening (2026-12-12):** the five-minute probe output is stored in `docs/perf/2026-12-11-load.txt` and linked from `RUNBOOK.md` section 11 (rerun steps, env overrides, never in production). `ProductionConfigValidator` now refuses the `prod` profile when login > 100/min, activation > 1000/h, ws-ticket > 600/min or chat > 600/min. A GitHub canary mismatch no longer stops the application: it logs one error, marks every connection `secret_unreadable`, shows a banner to the PM, and keeps everything else running; `APP_GITHUB_KEY_MISMATCH_STRICT=true` restores fail-fast. Procedure in `RUNBOOK.md` section 12; ADR 0015 updated.
- **Perf probe env names:** the override property for login is `app.security.login-rate-limit.max-attempts` (`APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS`), not `APP_AUTH_...`. Activation and ws-ticket limits now have placeholders too: `APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX/_WINDOW` and `APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX/_WINDOW`. Compose defaults stay at the production values; only the probe sets the env vars.

## Remaining Unverified / Manual Steps

1. **Git Commit & Push:** Git is read-only for the assistant; commit and push your changes when ready.
2. **Live macOS GUI Integration Tests:** Run `live_macos_phase5_test.dart` and `live_macos_chat_test.dart` in an unlocked macOS desktop session against `deploy/docker-compose.yml` (`MONGO_PORT=27018`).
3. **Android, Windows, Linux Builds/Runtime:** the Android debug APK builds on macOS and passes a live end-to-end test on the `Medium_Phone_API_37.0` emulator: `flutter test integration_test/live_android_flow_test.dart -d emulator-5554 --dart-define=LIVE_PM_PASSWORD=PmPassword123!` (sign in, every section, alerts switch, sign out). Windows and Linux still need CI (`.github/workflows/flutter-ci.yml`) or a host of that system.
4. **Android device links:** the app uses `http://10.0.2.2:8080` (emulator host loopback). For the emulator, run `adb reverse tcp:8080 tcp:8080` and `adb reverse tcp:9000 tcp:9000` so chat attachments (MinIO presigned URLs on `127.0.0.1:9000`) also reach the Mac. For a real phone, build with `--dart-define=API_BASE_URL=http://<mac-lan-ip>:8080` and set `MINIO_PRESIGN_ENDPOINT=http://<mac-lan-ip>:9000` in `deploy/.env`.
5. **Screen check:** the GitHub unreadable-secret banner, the settings form, the task date picker and the dialogs were never seen on screen. Open them once in an unlocked desktop session.

## Status Summary

- **Done:** every planned phase (1-5, 3d, 6a-6c), the SPEC section 11 screen audit, Stage 4a, the Stage A-D final closure (F1-F14), the five-minute performance probe (`PASS`, log in `docs/perf/2026-12-11-load.txt`), the production rate-limit guard and the GitHub key canary degrade mode. Backend `244` tests on both dispatchers, Flutter `118` tests, `flutter analyze` clean, macOS release build OK.
- **Needs CI:** the four workflows in `.github/workflows/` have not run on GitHub runners - backend both dispatchers, Flutter macOS/Windows/Linux/Android, Gitleaks and Trivy, and the Compose smoke test.
- **Needs a device or GUI:** Android runtime, Windows and Linux desktop runtime, and the live macOS GUI integration tests in an unlocked session; also one visual check of the new GitHub banner.
- **Platform parity:** the phone layout has a fifth "More" tab, because the left drawer had no button on a phone and Teams, Employees, Tasks, GitHub Activity and Settings were unreachable; notifications now initialize on Windows (AppUserModelId `com.promanage.ProManage`) and Linux, and the session/alerts files are written to the app support folder on Android and iOS (`path_provider`) instead of `HOME`, so the saved session and the alerts switch behave like macOS.
- **Known limitations:** `PushSender` is a no-op; `JWT_SECRET` rotation has no overlap window; the GitHub encryption key cannot be rotated in place (rotate each connection secret); Windows and Linux were never run on their own hosts.
