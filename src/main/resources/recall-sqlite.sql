CREATE TABLE IF NOT EXISTS chat_recall (
    reply_seq INTEGER PRIMARY KEY REFERENCES messages(seq) ON DELETE CASCADE,
    mode TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_recall_sources (
    reply_seq INTEGER NOT NULL REFERENCES chat_recall(reply_seq) ON DELETE CASCADE,
    citation_number INTEGER NOT NULL,
    memory_id INTEGER NOT NULL REFERENCES memories(id) ON DELETE CASCADE,
    source_seq INTEGER NOT NULL REFERENCES messages(seq) ON DELETE CASCADE,
    PRIMARY KEY (reply_seq, citation_number)
);

CREATE INDEX IF NOT EXISTS chat_recall_sources_message ON chat_recall_sources (source_seq);
CREATE INDEX IF NOT EXISTS chat_recall_sources_memory ON chat_recall_sources (memory_id);

CREATE TABLE IF NOT EXISTS memory_vector_index (
    collection_name TEXT NOT NULL,
    vector_key TEXT NOT NULL,
    ready INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (collection_name, vector_key)
);
