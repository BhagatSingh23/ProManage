-- Phase 3a-i: Postgres chat_rooms and chat_members tables

CREATE TABLE chat_rooms (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    team_id UUID REFERENCES teams(id) ON DELETE CASCADE,
    room_type VARCHAR(32) NOT NULL CHECK (room_type IN ('TEAM', 'LEADERSHIP')),
    name VARCHAR(150) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'READ_ONLY')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_chat_rooms_team_ref CHECK (
        (room_type = 'TEAM' AND team_id IS NOT NULL)
        OR (room_type = 'LEADERSHIP' AND team_id IS NULL)
    )
);

CREATE UNIQUE INDEX uq_chat_rooms_team
    ON chat_rooms (team_id)
    WHERE team_id IS NOT NULL;

CREATE UNIQUE INDEX uq_chat_rooms_leadership_project
    ON chat_rooms (project_id)
    WHERE room_type = 'LEADERSHIP';

CREATE INDEX idx_chat_rooms_project
    ON chat_rooms (project_id);

CREATE TABLE chat_members (
    id UUID PRIMARY KEY,
    room_id UUID NOT NULL REFERENCES chat_rooms(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_chat_members_room_user
    ON chat_members (room_id, user_id);

CREATE INDEX idx_chat_members_user_id
    ON chat_members (user_id);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'promanage_app') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE
            ON chat_rooms, chat_members
            TO promanage_app;
    END IF;
END
$$;
