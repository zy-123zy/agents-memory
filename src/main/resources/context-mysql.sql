CREATE TABLE IF NOT EXISTS memory_scopes (
    memory_id BIGINT NOT NULL PRIMARY KEY,
    kind VARCHAR(16) CHARACTER SET ascii NOT NULL,
    project_key VARCHAR(120) COLLATE utf8mb4_bin,
    project_name VARCHAR(80),
    CONSTRAINT fk_memory_scope_version FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE,
    CONSTRAINT chk_memory_scope_kind CHECK (
        (kind = 'project' AND project_key IS NOT NULL AND project_name IS NOT NULL)
        OR (kind IN ('preference', 'general') AND project_key IS NULL AND project_name IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
