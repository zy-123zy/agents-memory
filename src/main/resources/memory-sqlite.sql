CREATE TABLE IF NOT EXISTS memory_jobs (
    message_seq INTEGER PRIMARY KEY REFERENCES messages(seq) ON DELETE CASCADE,
    state TEXT NOT NULL DEFAULT 'pending',
    attempts INTEGER NOT NULL DEFAULT 0,
    available_at INTEGER NOT NULL DEFAULT 0,
    lease_token TEXT,
    last_error TEXT
);

CREATE INDEX IF NOT EXISTS memory_jobs_state_seq ON memory_jobs (state, message_seq);

CREATE TABLE IF NOT EXISTS memories (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    fact_key TEXT NOT NULL,
    active_key TEXT UNIQUE,
    label TEXT NOT NULL,
    fact_value TEXT NOT NULL,
    version INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    UNIQUE (fact_key, version)
);

CREATE TABLE IF NOT EXISTS memory_sources (
    memory_id INTEGER NOT NULL REFERENCES memories(id) ON DELETE CASCADE,
    message_seq INTEGER NOT NULL REFERENCES messages(seq) ON DELETE CASCADE,
    PRIMARY KEY (memory_id, message_seq)
);

CREATE INDEX IF NOT EXISTS memory_sources_message ON memory_sources (message_seq);
