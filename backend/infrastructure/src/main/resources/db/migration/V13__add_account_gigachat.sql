CREATE TABLE account_gigachat (
    account_id UUID PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
    secret BYTEA NOT NULL,
    scope TEXT NOT NULL CHECK (scope IN ('GIGACHAT_API_PERS', 'GIGACHAT_API_B2B', 'GIGACHAT_API_CORP')),
    used_tokens BIGINT NOT NULL DEFAULT 0 CHECK (used_tokens >= 0)
);
