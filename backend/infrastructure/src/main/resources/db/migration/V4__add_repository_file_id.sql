ALTER TABLE repository_tree_entries
    ADD COLUMN file_id UUID NOT NULL DEFAULT gen_random_uuid();

ALTER TABLE repository_tree_entries
    ADD CONSTRAINT repository_tree_entries_file_id_unique UNIQUE (file_id);
