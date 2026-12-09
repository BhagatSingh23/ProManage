#!/bin/bash
set -euo pipefail

APP_USER="${POSTGRES_APP_USER:-promanage_app}"
APP_PASSWORD="${POSTGRES_APP_PASSWORD:-promanage_app_dev_pw}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<-EOSQL
    DO \$\$
    BEGIN
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${APP_USER}') THEN
            CREATE ROLE "${APP_USER}" LOGIN PASSWORD '${APP_PASSWORD}';
        END IF;
    END
    \$\$;

    GRANT CONNECT ON DATABASE "${POSTGRES_DB}" TO "${APP_USER}";
    GRANT USAGE ON SCHEMA public TO "${APP_USER}";
EOSQL
