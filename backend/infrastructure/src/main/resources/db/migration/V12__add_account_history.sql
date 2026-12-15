CREATE TABLE account_history (
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    report_id VARCHAR(200) NOT NULL,
    summary TEXT NOT NULL,
    payload TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, report_id)
);

CREATE INDEX account_history_recent_idx ON account_history(account_id, updated_at DESC);
