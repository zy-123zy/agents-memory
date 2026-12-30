CREATE TABLE IF NOT EXISTS teams (
    id TEXT NOT NULL PRIMARY KEY,
    name TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS team_members (
    team_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    member_role TEXT NOT NULL CHECK (member_role IN ('admin', 'member')),
    PRIMARY KEY (team_id, user_id),
    FOREIGN KEY (team_id) REFERENCES teams(id)
);

CREATE TABLE IF NOT EXISTS agents (
    id TEXT NOT NULL PRIMARY KEY,
    team_id TEXT NOT NULL,
    name TEXT NOT NULL,
    UNIQUE (team_id, id),
    FOREIGN KEY (team_id) REFERENCES teams(id)
);

CREATE TABLE IF NOT EXISTS tasks (
    id TEXT NOT NULL PRIMARY KEY,
    team_id TEXT NOT NULL,
    agent_id TEXT NOT NULL,
    name TEXT NOT NULL,
    UNIQUE (team_id, agent_id, id),
    FOREIGN KEY (team_id, agent_id) REFERENCES agents(team_id, id)
);

-- 成员移出团队后保留会话归属，不能退回单机模式。
CREATE TABLE IF NOT EXISTS session_bindings (
    session_id TEXT NOT NULL PRIMARY KEY,
    team_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    agent_id TEXT NOT NULL,
    task_id TEXT NOT NULL,
    FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, agent_id, task_id) REFERENCES tasks(team_id, agent_id, id)
);

-- 每个版本独立授权，memory_id 同时是资产 ID。
CREATE TABLE IF NOT EXISTS assets (
    memory_id INTEGER NOT NULL PRIMARY KEY,
    team_id TEXT NOT NULL,
    owner_id TEXT NOT NULL,
    fact_key TEXT NOT NULL,
    visibility TEXT NOT NULL DEFAULT 'private' CHECK (visibility IN ('private', 'team', 'restricted')),
    UNIQUE (team_id, memory_id),
    FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE,
    FOREIGN KEY (team_id) REFERENCES teams(id)
);

CREATE TABLE IF NOT EXISTS asset_grants (
    team_id TEXT NOT NULL,
    memory_id INTEGER NOT NULL,
    user_id TEXT NOT NULL,
    PRIMARY KEY (memory_id, user_id),
    FOREIGN KEY (team_id, memory_id) REFERENCES assets(team_id, memory_id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, user_id) REFERENCES team_members(team_id, user_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS agent_asset_bindings (
    team_id TEXT NOT NULL,
    agent_id TEXT NOT NULL,
    memory_id INTEGER NOT NULL,
    PRIMARY KEY (agent_id, memory_id),
    FOREIGN KEY (team_id, memory_id) REFERENCES assets(team_id, memory_id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, agent_id) REFERENCES agents(team_id, id)
);

-- 删除记忆时仍需知道哪些历史回复依赖它，不能级联删除 memory_id。
CREATE TABLE IF NOT EXISTS reply_dependencies (
    reply_seq INTEGER NOT NULL,
    memory_id INTEGER NOT NULL,
    PRIMARY KEY (reply_seq, memory_id),
    FOREIGN KEY (reply_seq) REFERENCES messages(seq) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS sessions_by_member ON session_bindings (user_id, team_id);
CREATE INDEX IF NOT EXISTS assets_by_owner ON assets (team_id, owner_id);
