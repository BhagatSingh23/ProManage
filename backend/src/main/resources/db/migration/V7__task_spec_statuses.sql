ALTER TABLE tasks
    DROP CONSTRAINT IF EXISTS tasks_status_check;

UPDATE tasks
SET status = 'COMPLETED'
WHERE status = 'DONE';

ALTER TABLE tasks
    ADD CONSTRAINT tasks_status_check
        CHECK (status IN ('BACKLOG', 'TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'COMPLETED'));
