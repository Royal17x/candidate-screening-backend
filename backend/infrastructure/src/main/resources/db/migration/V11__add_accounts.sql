CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(256) NOT NULL,
    display_name VARCHAR(80) NOT NULL,
    avatar VARCHAR(24) NOT NULL DEFAULT 'violet',
    terms_version VARCHAR(32) NOT NULL,
    accepted_at TIMESTAMPTZ NOT NULL
);

ALTER TABLE sessions
    ADD COLUMN account_id UUID REFERENCES accounts(id) ON DELETE CASCADE,
    ADD COLUMN revoked BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX sessions_account_idx ON sessions(account_id) WHERE account_id IS NOT NULL;

ALTER TABLE analyses
    DROP CONSTRAINT analyses_owner_session_id_fkey,
    ADD FOREIGN KEY (owner_session_id) REFERENCES sessions(id) ON DELETE CASCADE;

ALTER TABLE github_connections
    DROP CONSTRAINT github_connections_owner_session_id_fkey,
    ADD FOREIGN KEY (owner_session_id) REFERENCES sessions(id) ON DELETE CASCADE;
