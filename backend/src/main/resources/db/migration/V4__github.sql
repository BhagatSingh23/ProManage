-- Phase 4a-i: GitHub connections, repositories, mappings, delivery ingestion and per-team delivery status

CREATE TABLE github_connections (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(150) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    secret_ciphertext TEXT NOT NULL,
    secret_key_version SMALLINT NOT NULL,
    secret_created_at TIMESTAMPTZ NOT NULL,
    notify_unassigned_repo_events BOOLEAN NOT NULL DEFAULT false,
    created_by_user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_github_connections_project_name
    ON github_connections (project_id, LOWER(name));

CREATE TABLE github_repositories (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    connection_id UUID NOT NULL REFERENCES github_connections(id) ON DELETE CASCADE,
    github_repo_id BIGINT NOT NULL,
    full_name VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_github_repositories_connection_repo
    ON github_repositories (connection_id, github_repo_id);
CREATE UNIQUE INDEX uq_github_repositories_connection_full_name
    ON github_repositories (connection_id, LOWER(full_name));
CREATE INDEX idx_github_repositories_project
    ON github_repositories (project_id);

CREATE TABLE repository_team_mappings (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    repository_id UUID NOT NULL REFERENCES github_repositories(id) ON DELETE CASCADE,
    team_id UUID NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    event_types TEXT[] NOT NULL DEFAULT '{}',
    branch_patterns TEXT[] NOT NULL DEFAULT '{}',
    labels TEXT[] NOT NULL DEFAULT '{}',
    created_by_user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_repository_team_mappings_repository_team
    ON repository_team_mappings (repository_id, team_id);
CREATE INDEX idx_repository_team_mappings_team
    ON repository_team_mappings (team_id);

CREATE TABLE github_deliveries (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    connection_id UUID NOT NULL REFERENCES github_connections(id) ON DELETE RESTRICT,
    delivery_id VARCHAR(100) NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    github_repo_id BIGINT,
    repo_full_name VARCHAR(200),
    actor_login VARCHAR(100),
    status VARCHAR(32) NOT NULL CHECK (status IN
        ('RECEIVED', 'ROUTED', 'UNASSIGNED', 'IGNORED', 'DEAD')),
    raw_payload BYTEA,
    outbox_event_id UUID,
    received_at TIMESTAMPTZ NOT NULL,
    routed_at TIMESTAMPTZ,
    payload_purged_at TIMESTAMPTZ,
    last_error TEXT
);

CREATE UNIQUE INDEX uq_github_deliveries_connection_delivery
    ON github_deliveries (connection_id, delivery_id);
CREATE INDEX idx_github_deliveries_status_received
    ON github_deliveries (status, received_at);
CREATE INDEX idx_github_deliveries_missing_outbox
    ON github_deliveries (received_at)
    WHERE status = 'RECEIVED' AND outbox_event_id IS NULL;

CREATE TABLE github_delivery_team_status (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    delivery_id UUID NOT NULL REFERENCES github_deliveries(id) ON DELETE CASCADE,
    team_id UUID NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    status VARCHAR(32) NOT NULL CHECK (status IN
        ('PENDING', 'DELIVERED', 'FAILED', 'DEAD', 'SKIPPED_TEAM_ARCHIVED')),
    attempts INT NOT NULL DEFAULT 0,
    message_id UUID,
    last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_github_delivery_team_status_delivery_team
    ON github_delivery_team_status (delivery_id, team_id);
CREATE INDEX idx_github_delivery_team_status_status
    ON github_delivery_team_status (status);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'promanage_app') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE
            ON github_connections, github_repositories, repository_team_mappings,
               github_deliveries, github_delivery_team_status
            TO promanage_app;
    END IF;
END
$$;
