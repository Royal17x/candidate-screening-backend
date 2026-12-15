ALTER TABLE analyses
    ADD COLUMN stage TEXT,
    ADD COLUMN progress_percent INTEGER NOT NULL DEFAULT 0
        CHECK (progress_percent BETWEEN 0 AND 100),
    ADD COLUMN failure_code TEXT,
    ADD COLUMN repository_branch TEXT,
    ADD COLUMN commit_sha TEXT,
    ADD COLUMN tree_sha TEXT,
    ADD COLUMN tree_ready BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN tree_truncated BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE repository_tree_entries (
    analysis_id UUID NOT NULL REFERENCES analyses (id) ON DELETE CASCADE,
    path TEXT NOT NULL,
    kind TEXT NOT NULL,
    mode TEXT NOT NULL,
    object_sha TEXT NOT NULL,
    size_bytes BIGINT,
    PRIMARY KEY (analysis_id, path)
);