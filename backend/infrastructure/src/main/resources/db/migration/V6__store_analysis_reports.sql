CREATE TABLE analysis_reports (
    analysis_id UUID PRIMARY KEY REFERENCES analyses (id) ON DELETE CASCADE,
    payload JSONB NOT NULL
);
