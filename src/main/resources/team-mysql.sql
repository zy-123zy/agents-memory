CREATE TABLE IF NOT EXISTS teams (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    name VARCHAR(80) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS team_members (
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_role VARCHAR(12) NOT NULL CHECK (member_role IN ('admin', 'member')),
    PRIMARY KEY (team_id, user_id),
    FOREIGN KEY (team_id) REFERENCES teams(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agents (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(80) NOT NULL,
    UNIQUE (team_id, id),
    FOREIGN KEY (team_id) REFERENCES teams(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tasks (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    agent_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(80) NOT NULL,
    UNIQUE (team_id, agent_id, id),
    FOREIGN KEY (team_id, agent_id) REFERENCES agents(team_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 成员移出团队后保留会话归属，不能退回单机模式。
CREATE TABLE IF NOT EXISTS session_bindings (
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    agent_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    KEY sessions_by_member (user_id, team_id),
    FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, agent_id, task_id) REFERENCES tasks(team_id, agent_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 每个版本独立授权，memory_id 同时是资产 ID。
CREATE TABLE IF NOT EXISTS assets (
    memory_id BIGINT NOT NULL PRIMARY KEY,
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fact_key VARCHAR(160) NOT NULL,
    visibility VARCHAR(12) NOT NULL DEFAULT 'private' CHECK (visibility IN ('private', 'team', 'restricted')),
    KEY assets_by_owner (team_id, owner_id),
    UNIQUE (team_id, memory_id),
    FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE,
    FOREIGN KEY (team_id) REFERENCES teams(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS asset_grants (
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    memory_id BIGINT NOT NULL,
    user_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (memory_id, user_id),
    FOREIGN KEY (team_id, memory_id) REFERENCES assets(team_id, memory_id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, user_id) REFERENCES team_members(team_id, user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_asset_bindings (
    team_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    agent_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    memory_id BIGINT NOT NULL,
    PRIMARY KEY (agent_id, memory_id),
    FOREIGN KEY (team_id, memory_id) REFERENCES assets(team_id, memory_id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, agent_id) REFERENCES agents(team_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 删除记忆时仍需知道哪些历史回复依赖它，不能级联删除 memory_id。
CREATE TABLE IF NOT EXISTS reply_dependencies (
    reply_seq BIGINT NOT NULL,
    memory_id BIGINT NOT NULL,
    PRIMARY KEY (reply_seq, memory_id),
    FOREIGN KEY (reply_seq) REFERENCES messages(seq) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
