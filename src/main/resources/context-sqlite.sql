CREATE TABLE IF NOT EXISTS memory_scopes (
    memory_id INTEGER PRIMARY KEY REFERENCES memories(id) ON DELETE CASCADE,
    kind TEXT NOT NULL,
    project_key TEXT,
    project_name TEXT,
    CHECK (
        (kind = 'project' AND project_key IS NOT NULL AND project_name IS NOT NULL)
        OR (kind IN ('preference', 'general') AND project_key IS NULL AND project_name IS NULL)
    )
);
