CREATE TABLE github_connections (
    id UUID PRIMARY KEY,
    owner_session_id UUID NOT NULL REFERENCES sessions (id),
    status TEXT NOT NULL CHECK (status IN ('PENDING','CONNECTED','DENIED','EXPIRED','REVOKED')),
    state_hash VARCHAR(64) UNIQUE,
    token_cipher BYTEA,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX github_connections_owner_idx ON github_connections (owner_session_id);
CREATE INDEX github_connections_expiry_idx ON github_connections (expires_at);

ALTER TABLE analyses ADD COLUMN github_connection_id UUID REFERENCES github_connections (id) ON DELETE SET NULL;
