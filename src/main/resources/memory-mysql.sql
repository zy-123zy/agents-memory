CREATE TABLE IF NOT EXISTS memory_jobs (
    message_seq BIGINT NOT NULL PRIMARY KEY,
    state VARCHAR(12) NOT NULL DEFAULT 'pending',
    attempts INT NOT NULL DEFAULT 0,
    available_at BIGINT NOT NULL DEFAULT 0,
    lease_token CHAR(36),
    last_error VARCHAR(48),
    KEY memory_jobs_state_seq (state, message_seq),
    CONSTRAINT fk_memory_jobs_message FOREIGN KEY (message_seq) REFERENCES messages(seq) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS memories (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    fact_key VARCHAR(160) COLLATE utf8mb4_bin NOT NULL,
    active_key VARCHAR(160) COLLATE utf8mb4_bin UNIQUE,
    label VARCHAR(120) NOT NULL,
    fact_value VARCHAR(600) NOT NULL,
    version INT NOT NULL,
    created_at BIGINT NOT NULL,
    UNIQUE KEY memory_key_version (fact_key, version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS memory_sources (
    memory_id BIGINT NOT NULL,
    message_seq BIGINT NOT NULL,
    PRIMARY KEY (memory_id, message_seq),
    KEY memory_sources_message (message_seq),
    CONSTRAINT fk_memory_sources_memory FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE,
    CONSTRAINT fk_memory_sources_message FOREIGN KEY (message_seq) REFERENCES messages(seq) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
