CREATE TABLE analyses (
    id UUID PRIMARY KEY,
    owner_session_id UUID NOT NULL REFERENCES sessions (id),
    repository_url TEXT NOT NULL,
    access_mode TEXT NOT NULL CHECK (access_mode IN ('PUBLIC', 'PRIVATE')),
    settings_snapshot JSONB NOT NULL,
    status TEXT NOT NULL CHECK (
        status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED')
    ),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,

    UNIQUE (owner_session_id, id)
);

CREATE INDEX analyses_owner_created_idx
    ON analyses (owner_session_id, created_at DESC);

CREATE INDEX analyses_expires_at_idx
    ON analyses (expires_at)
    WHERE expires_at IS NOT NULL;

CREATE TABLE analysis_jobs (
    analysis_id UUID PRIMARY KEY REFERENCES analyses (id) ON DELETE CASCADE,
    status TEXT NOT NULL CHECK (
        status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')
    ),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL,
    lease_until TIMESTAMPTZ,
    lease_token UUID,
    cancel_requested_at TIMESTAMPTZ
);

CREATE INDEX analysis_jobs_queue_idx
    ON analysis_jobs (status, next_attempt_at);

CREATE TABLE idempotency_records (
    owner_session_id UUID NOT NULL,
    idempotency_key UUID NOT NULL,
    analysis_id UUID NOT NULL,
    request_hash BYTEA NOT NULL CHECK (octet_length(request_hash) = 32),

    PRIMARY KEY (owner_session_id, idempotency_key),
    FOREIGN KEY (owner_session_id, analysis_id)
        REFERENCES analyses (owner_session_id, id) ON DELETE CASCADE
);