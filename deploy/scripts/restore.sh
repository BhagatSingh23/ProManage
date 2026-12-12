#!/usr/bin/env bash
# Restore a backup produced by backup.sh.
#
#   ./deploy/scripts/restore.sh <backup-directory>
#
# The stack must be running. Backend, Redis and MinIO are stopped while the data
# is replaced so that no writes happen during the restore.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE="${COMPOSE_FILE:-$SCRIPT_DIR/../docker-compose.yml}"
SRC="${1:?usage: restore.sh <backup-directory>}"

compose() {
  if [[ -n "${ENV_FILE:-}" ]]; then
    docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"
  else
    docker compose -f "$COMPOSE_FILE" "$@"
  fi
}

for file in postgres.dump mongo.archive.gz redis-data.tar.gz minio-data.tar.gz; do
  [[ -f "$SRC/$file" ]] || { echo "missing $SRC/$file" >&2; exit 1; }
done

POSTGRES_DB="$(compose exec -T postgres printenv POSTGRES_DB | tr -d '\r')"
POSTGRES_USER="$(compose exec -T postgres printenv POSTGRES_USER | tr -d '\r')"
MONGO_ROOT_USER="$(compose exec -T mongo printenv MONGO_INITDB_ROOT_USERNAME | tr -d '\r')"
MONGO_ROOT_PASS="$(compose exec -T mongo printenv MONGO_INITDB_ROOT_PASSWORD | tr -d '\r')"
MONGO_DB="$(compose exec -T mongo printenv MONGO_INITDB_DATABASE | tr -d '\r')"

echo "Stopping backend, redis and minio"
compose stop backend redis minio

echo "Restoring Postgres"
compose exec -T postgres pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --no-owner < "$SRC/postgres.dump"

echo "Restoring MongoDB ($MONGO_DB)"
compose exec -T mongo mongorestore \
  --username "$MONGO_ROOT_USER" \
  --password "$MONGO_ROOT_PASS" \
  --authenticationDatabase admin \
  --nsInclude="${MONGO_DB}.*" \
  --drop --archive --gzip < "$SRC/mongo.archive.gz"

echo "Restoring Redis data (container is stopped)"
docker run --rm \
  --volumes-from "$(compose ps -q --all redis)" \
  -v "$SRC":/backup:ro \
  alpine:3.20 sh -c 'rm -rf /data/* && tar xzf /backup/redis-data.tar.gz -C /data'

echo "Restoring MinIO data (container is stopped)"
docker run --rm \
  --volumes-from "$(compose ps -q --all minio)" \
  -v "$SRC":/backup:ro \
  alpine:3.20 sh -c 'rm -rf /data/* && tar xzf /backup/minio-data.tar.gz -C /data'

echo "Starting the stack"
compose up -d --wait

echo "Restore complete. Verify /actuator/health/readiness and log in."
