CREATE TABLE ai_daily_budget (
    budget_day DATE PRIMARY KEY,
    reserved_tokens BIGINT NOT NULL CHECK (reserved_tokens >= 0)
);
