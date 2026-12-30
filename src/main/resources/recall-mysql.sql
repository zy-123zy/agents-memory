CREATE TABLE IF NOT EXISTS chat_recall (
    reply_seq BIGINT NOT NULL PRIMARY KEY,
    mode VARCHAR(16) NOT NULL,
    CONSTRAINT fk_chat_recall_reply FOREIGN KEY (reply_seq) REFERENCES messages(seq) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS chat_recall_sources (
    reply_seq BIGINT NOT NULL,
    citation_number INT NOT NULL,
    memory_id BIGINT NOT NULL,
    source_seq BIGINT NOT NULL,
    PRIMARY KEY (reply_seq, citation_number),
    CONSTRAINT fk_chat_recall_sources_reply FOREIGN KEY (reply_seq) REFERENCES chat_recall(reply_seq) ON DELETE CASCADE,
    CONSTRAINT fk_chat_recall_sources_memory FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_recall_sources_source FOREIGN KEY (source_seq) REFERENCES messages(seq) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS memory_vector_index (
    collection_name VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    vector_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ready TINYINT NOT NULL DEFAULT 0,
    PRIMARY KEY (collection_name, vector_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
