CREATE TABLE source_files (
    file_id UUID PRIMARY KEY REFERENCES repository_tree_entries (file_id) ON DELETE CASCADE,
    content BYTEA NOT NULL CHECK (octet_length(content) <= 262144)
);
