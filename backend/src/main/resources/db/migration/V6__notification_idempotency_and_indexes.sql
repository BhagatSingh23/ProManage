ALTER TABLE notifications
    ADD COLUMN outbox_event_id UUID;

CREATE UNIQUE INDEX uq_notifications_outbox_user
    ON notifications (outbox_event_id, user_id)
    WHERE outbox_event_id IS NOT NULL;

CREATE INDEX idx_audit_logs_created_at
    ON audit_logs (created_at DESC, id DESC);

CREATE INDEX idx_outbox_events_status_created
    ON outbox_events (status, created_at DESC);
