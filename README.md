# ProManage

Corporate team management and engineering collaboration platform. See [docs/SPEC.md](docs/SPEC.md) for the full specification and [docs/PROGRESS.md](docs/PROGRESS.md) for current implementation status.

## Repository Layout

- `/backend`: Spring Boot 3.4 (Java 21, Maven) REST API, Flyway migrations, Postgres outbox & audit log.
- `/app`: Flutter client (Material 3, Riverpod, GoRouter, Dio) for macOS, Windows, Linux and Android.
- `/deploy`: Docker Compose stack for dev (`docker-compose.yml`, `postgres`, `mongo`, `redis`, `minio`, `mailpit`, `backend`), production (`docker-compose.prod.yml`), `.env.example`, `.env.prod.example`, a sample Caddyfile and `scripts/`.
- `/docs`: Specification (`SPEC.md`), status (`PROGRESS.md`), acceptance matrix (`ACCEPTANCE.md`), runbook (`RUNBOOK.md`), build guide (`BUILD.md`), and architecture decision records (`docs/adr/`).
- `/scripts`: standalone tools such as `perf-load.py`.

## Prerequisites

- **Java 21** and **Maven 3.9+**
- **Docker** and **Docker Compose**
- **Flutter `3.50.1`** (stable channel, Dart `3.14.0`) for `/app`

## Running the Backend Stack with Docker Compose

1. Copy the example environment file and customize values for your environment (never commit `deploy/.env`):
   ```bash
   cp deploy/.env.example deploy/.env
   ```
   > If a local database/broker already occupies a default port (for example `27017` for MongoDB), override `MONGO_PORT` (e.g., `27018`) in `deploy/.env`.
2. Start the stack:
   ```bash
   cd deploy
   docker compose up --build -d --wait
   ```
3. Check service health and backend readiness:
   ```bash
   docker compose ps
   curl -i http://127.0.0.1:8080/actuator/health/readiness
   ```
4. Activate the bootstrapped Project Manager:
   - `BOOTSTRAP_PM_EMAIL` seeds a `PENDING_ACTIVATION` PM account without storing any password in `.env`.
   - Open Mailpit at `http://127.0.0.1:8025` to retrieve the single-use activation token, then activate via `POST /api/v1/auth/activate`.

## Production

```bash
cd deploy
cp .env.prod.example .env.prod      # fill in every secret
cp Caddyfile.example /etc/caddy/Caddyfile   # replace the host name
./scripts/backup.sh
```

See [docs/RUNBOOK.md](docs/RUNBOOK.md) for upgrade, rollback, secret rotation, DLQ replay and
dependency-outage behaviour, and [docs/BUILD.md](docs/BUILD.md) for all platform builds.

## Security & Container Notes

- **Localhost port binding:** All Compose ports (`5432`, `27017`, `6379`, `9000`, `9001`, `1025`, `8025`, `8080`) bind exclusively to `127.0.0.1` so local dev services are not exposed on network interfaces.
- **Database & cache credentials:** Postgres uses separate roles (`promanage_migrator` for Flyway DDL, `promanage_app` with least-privilege runtime DML and append-only `audit_logs`); MongoDB and Redis require authentication via `MONGO_INITDB_ROOT_PASSWORD` and `REDIS_PASSWORD` from `.env`.
- **Non-root backend container:** The backend runtime image (`backend/Dockerfile`) runs as the unprivileged `promanage` user with read-only permissions (`0440`) on `/app/app.jar`.
- **JWT secret:** Outside the `dev` profile, startup fails unless `JWT_SECRET` is at least 32 bytes.

## Running Backend Tests

Backend tests use JUnit 5 and Testcontainers (`postgres:16-alpine`):

```bash
cd backend
mvn -B clean verify
```

> Note: On Docker Engine 29+ (minimum API version 1.40) with Testcontainers 1.20.x, pass `-Dapi.version=1.44` if needed. If your environment blocks Testcontainers Ryuk's socket, also set `TESTCONTAINERS_RYUK_DISABLED=true`.

## Running the Flutter App (`/app`)

```bash
cd app
flutter pub get
flutter analyze
flutter test
flutter run -d macos --dart-define=API_BASE_URL=http://127.0.0.1:8080
```

- `API_BASE_URL` is optional: defaults to `http://10.0.2.2:8080` on Android and `http://127.0.0.1:8080` on desktop targets.
