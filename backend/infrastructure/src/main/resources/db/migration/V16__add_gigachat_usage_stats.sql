ALTER TABLE accounts
    ADD COLUMN gigachat_used_tokens BIGINT NOT NULL DEFAULT 0 CHECK (gigachat_used_tokens >= 0),
    ADD COLUMN gigachat_token_budget BIGINT NOT NULL DEFAULT 100000
        CHECK (gigachat_token_budget BETWEEN 1 AND 1000000000);

UPDATE accounts AS account
SET gigachat_used_tokens = connection.used_tokens
FROM account_gigachat AS connection
WHERE connection.account_id = account.id;

ALTER TABLE account_gigachat DROP COLUMN used_tokens;

CREATE TABLE account_gigachat_daily_usage (
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    usage_day DATE NOT NULL,
    used_tokens BIGINT NOT NULL CHECK (used_tokens > 0),
    PRIMARY KEY (account_id, usage_day)
);
