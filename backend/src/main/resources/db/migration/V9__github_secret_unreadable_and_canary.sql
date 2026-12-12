ALTER TABLE github_connections
    ADD COLUMN secret_unreadable BOOLEAN NOT NULL DEFAULT false;

CREATE TABLE github_encryption_canary (
    id SMALLINT PRIMARY KEY,
    ciphertext TEXT NOT NULL,
    key_version SMALLINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON github_encryption_canary TO promanage_app;
