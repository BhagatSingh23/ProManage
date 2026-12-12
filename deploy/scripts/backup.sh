#!/usr/bin/env bash
# Back up Postgres, MongoDB, Redis (AOF files) and MinIO objects from a running stack.
#
#   ./deploy/scripts/backup.sh [output-directory]
#
# Environment:
#   COMPOSE_FILE   compose file to use (default: deploy/docker-compose.yml)
#   ENV_FILE       optional --env-file passed to docker compose
#   POSTGRES_DB / POSTGRES_USER / MONGO_INITDB_ROOT_USERNAME /
#   MONGO_INITDB_ROOT_PASSWORD are read from the compose environment.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE="${COMPOSE_FILE:-$SCRIPT_DIR/../docker-compose.yml}"
OUT="${1:-$SCRIPT_DIR/../backups/$(date -u +%Y%m%dT%H%M%SZ)}"

compose() {
  if [[ -n "${ENV_FILE:-}" ]]; then
    docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"
  else
    docker compose -f "$COMPOSE_FILE" "$@"
  fi
}

mkdir -p "$OUT"

POSTGRES_DB="$(compose exec -T postgres printenv POSTGRES_DB | tr -d '\r')"
POSTGRES_USER="$(compose exec -T postgres printenv POSTGRES_USER | tr -d '\r')"
MONGO_ROOT_USER="$(compose exec -T mongo printenv MONGO_INITDB_ROOT_USERNAME | tr -d '\r')"
MONGO_ROOT_PASS="$(compose exec -T mongo printenv MONGO_INITDB_ROOT_PASSWORD | tr -d '\r')"
MONGO_DB="$(compose exec -T mongo printenv MONGO_INITDB_DATABASE | tr -d '\r')"

echo "Backing up Postgres ($POSTGRES_DB) to $OUT/postgres.dump"
compose exec -T postgres pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc > "$OUT/postgres.dump"

echo "Backing up MongoDB ($MONGO_DB) to $OUT/mongo.archive.gz"
compose exec -T mongo mongodump \
  --username "$MONGO_ROOT_USER" \
  --password "$MONGO_ROOT_PASS" \
  --authenticationDatabase admin \
  --db "$MONGO_DB" \
  --archive --gzip > "$OUT/mongo.archive.gz"

echo "Backing up Redis AOF files to $OUT/redis-data.tar.gz"
docker run --rm \
  --volumes-from "$(compose ps -q redis)" \
  -v "$OUT":/backup \
  alpine:3.20 tar czf /backup/redis-data.tar.gz -C /data .

echo "Backing up MinIO objects to $OUT/minio-data.tar.gz"
docker run --rm \
  --volumes-from "$(compose ps -q minio)" \
  -v "$OUT":/backup \
  alpine:3.20 tar czf /backup/minio-data.tar.gz -C /data .

echo "Backup complete: $OUT"
ls -lh "$OUT"
