CREATE TABLE analysis_admissions (
    analysis_id UUID PRIMARY KEY,
    owner_session_id UUID NOT NULL REFERENCES sessions (id) ON DELETE CASCADE,
    admitted_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX analysis_admissions_owner_time_idx
    ON analysis_admissions (owner_session_id, admitted_at);
CREATE INDEX analysis_admissions_time_idx ON analysis_admissions (admitted_at);

INSERT INTO analysis_admissions (analysis_id, owner_session_id, admitted_at)
SELECT id, owner_session_id, created_at
FROM analyses
WHERE created_at > now() - INTERVAL '1 hour';
