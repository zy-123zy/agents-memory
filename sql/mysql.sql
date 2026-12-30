-- MySQL 8.0.43，初始化 L0。启动时由 Spring 补齐记忆、团队和权限表。
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS agent_memory
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE agent_memory;

CREATE TABLE IF NOT EXISTS sessions (
    id         CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Java 生成的会话 UUID',
    title      VARCHAR(80) NOT NULL COMMENT '会话标题',
    created_at BIGINT NOT NULL COMMENT '创建时间，Unix 毫秒',
    updated_at BIGINT NOT NULL COMMENT '最近消息时间，Unix 毫秒',
    PRIMARY KEY (id),
    KEY idx_sessions_recent (updated_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话列表';

CREATE TABLE IF NOT EXISTS messages (
    seq         BIGINT NOT NULL AUTO_INCREMENT COMMENT '消息顺序及分页游标',
    session_id  CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属会话 UUID',
    external_id VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL COMMENT '消息编号，重试时复用',
    role        VARCHAR(16) COLLATE utf8mb4_0900_bin NOT NULL COMMENT 'user 用户，assistant 助手',
    content     MEDIUMTEXT NOT NULL COMMENT '原始消息正文',
    created_at  BIGINT NOT NULL COMMENT '写入时间，Unix 毫秒',
    PRIMARY KEY (seq),
    UNIQUE KEY uk_messages_external (session_id, external_id),
    KEY idx_messages_page (session_id, seq),
    CONSTRAINT fk_messages_session FOREIGN KEY (session_id) REFERENCES sessions (id),
    CONSTRAINT chk_messages_role CHECK (role IN ('user', 'assistant'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='L0 原始聊天消息';
