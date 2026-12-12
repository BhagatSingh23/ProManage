ALTER TABLE tasks
    ADD COLUMN github_issue_url VARCHAR(500),
    ADD COLUMN github_issue_number INTEGER,
    ADD COLUMN github_repo_id BIGINT;

CREATE INDEX IF NOT EXISTS idx_tasks_due_date_open
    ON tasks (team_id, due_date)
    WHERE due_date IS NOT NULL AND status <> 'COMPLETED';

CREATE INDEX IF NOT EXISTS idx_notifications_user_unread_chat_route
    ON notifications (user_id, link_route)
    WHERE read_at IS NULL AND kind = 'CHAT_MESSAGE';

CREATE INDEX IF NOT EXISTS idx_audit_logs_actor_created
    ON audit_logs (actor_user_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_audit_logs_target_id_created
    ON audit_logs (target_id, created_at DESC);
