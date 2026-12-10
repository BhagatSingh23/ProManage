CREATE TABLE tasks (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id           UUID NOT NULL REFERENCES projects(id) ON DELETE RESTRICT,
    team_id              UUID NOT NULL REFERENCES teams(id) ON DELETE RESTRICT,
    title                VARCHAR(200) NOT NULL,
    description          TEXT,
    status               VARCHAR(20) NOT NULL DEFAULT 'TODO'
                             CHECK (status IN ('TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE')),
    priority             VARCHAR(20) NOT NULL DEFAULT 'MEDIUM'
                             CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    assignee_employee_id UUID REFERENCES employees(id) ON DELETE SET NULL,
    created_by_user_id   UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    github_pr_url        VARCHAR(500),
    due_date             TIMESTAMPTZ,
    version              BIGINT NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_tasks_team_status_updated
    ON tasks (team_id, status, updated_at DESC);

CREATE INDEX idx_tasks_assignee_status
    ON tasks (assignee_employee_id, status);

CREATE INDEX idx_tasks_project
    ON tasks (project_id);

CREATE TABLE notifications (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    kind       VARCHAR(40) NOT NULL,
    title      VARCHAR(200) NOT NULL,
    body       TEXT NOT NULL,
    link_route VARCHAR(255),
    read_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_notifications_user_read_created
    ON notifications (user_id, read_at, created_at DESC);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'promanage_app') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE
            ON tasks, notifications
            TO promanage_app;
    END IF;
END
$$;
