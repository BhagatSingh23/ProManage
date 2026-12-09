-- Phase 2: employees extensions, teams, team_memberships, outbox seq/PUBLISHED, processed_events

ALTER TABLE employees
    ADD COLUMN department VARCHAR(150),
    ADD COLUMN github_username VARCHAR(100);

ALTER TABLE employees DROP CONSTRAINT IF EXISTS employees_status_check;
ALTER TABLE employees ADD CONSTRAINT employees_status_check
    CHECK (status IN ('UNINVITED', 'INVITED', 'ACTIVE', 'SUSPENDED', 'LEFT'));

CREATE UNIQUE INDEX uq_employees_project_github
    ON employees (project_id, LOWER(github_username))
    WHERE github_username IS NOT NULL;

CREATE TABLE teams (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(100) NOT NULL,
    slug VARCHAR(100) NOT NULL,
    description TEXT,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    archived_at TIMESTAMPTZ,
    created_by_user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_teams_project_slug
    ON teams (project_id, LOWER(slug));
CREATE UNIQUE INDEX uq_teams_project_active_name
    ON teams (project_id, LOWER(name))
    WHERE status = 'ACTIVE';
CREATE INDEX idx_teams_project_status
    ON teams (project_id, status);

CREATE TABLE team_memberships (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    team_id UUID NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    employee_id UUID NOT NULL REFERENCES employees(id) ON DELETE RESTRICT,
    role VARCHAR(32) NOT NULL CHECK (role IN ('PM', 'LEAD', 'SENIOR', 'ENGINEER')),
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REMOVED')),
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    removed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_team_active_member
    ON team_memberships (team_id, employee_id)
    WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX uq_team_active_lead
    ON team_memberships (team_id)
    WHERE role = 'LEAD' AND status = 'ACTIVE';
CREATE UNIQUE INDEX uq_team_active_pm
    ON team_memberships (team_id)
    WHERE role = 'PM' AND status = 'ACTIVE';
CREATE INDEX idx_team_memberships_employee
    ON team_memberships (employee_id)
    WHERE status = 'ACTIVE';

ALTER TABLE outbox_events
    ADD COLUMN seq BIGSERIAL NOT NULL,
    ADD COLUMN published_at TIMESTAMPTZ;

ALTER TABLE outbox_events DROP CONSTRAINT IF EXISTS outbox_events_status_check;
ALTER TABLE outbox_events ADD CONSTRAINT outbox_events_status_check
    CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'DONE', 'FAILED', 'DEAD'));

CREATE INDEX idx_outbox_published_stale
    ON outbox_events (published_at)
    WHERE status = 'PUBLISHED';
CREATE INDEX idx_outbox_pending_seq
    ON outbox_events (seq ASC)
    WHERE status IN ('PENDING', 'FAILED');

CREATE TABLE processed_events (
    event_id UUID NOT NULL,
    consumer_group VARCHAR(100) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (event_id, consumer_group)
);

CREATE INDEX idx_processed_events_processed_at
    ON processed_events (processed_at);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'promanage_app') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE
            ON teams, team_memberships, processed_events
            TO promanage_app;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO promanage_app;
    END IF;
END
$$;
