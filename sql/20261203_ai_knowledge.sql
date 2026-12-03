-- 在 20261130_ai_private_file.sql 和 20261130_ai_chat.sql 之后执行。
ALTER TABLE knowledge_base
    ADD COLUMN source_version BIGINT NULL COMMENT '最近保存的源文件版本',
    ADD COLUMN active_source_version BIGINT NULL COMMENT '在用构建对应的源文件版本',
    ADD COLUMN active_build_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN current_job_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN deleted_at BIGINT NULL COMMENT '逻辑删除时间（毫秒）';

CREATE TABLE knowledge_file_version (
    knowledge_id BIGINT NOT NULL,
    source_version BIGINT NOT NULL,
    file_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    legacy_url VARCHAR(255) NULL,
    retire_at BIGINT NULL COMMENT '可清理私有源文件的时间（毫秒）',
    purged_at BIGINT NULL,
    PRIMARY KEY (knowledge_id, source_version),
    UNIQUE KEY uk_knowledge_file (file_id),
    KEY ix_knowledge_file_retire (purged_at, retire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 旧行只登记已有关联，保留 remark；占位切片不会成为活动索引。
INSERT INTO knowledge_file_version (knowledge_id, source_version, legacy_url)
SELECT id, 1, document_url FROM knowledge_base WHERE COALESCE(document_url, '') <> '';
UPDATE knowledge_base k JOIN knowledge_file_version f ON f.knowledge_id = k.id
SET k.source_version = f.source_version;

CREATE TABLE knowledge_job (
    job_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    knowledge_id BIGINT NOT NULL,
    job_type VARCHAR(8) CHARACTER SET ascii NOT NULL,
    source_version BIGINT NULL,
    request_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    pipeline_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_build_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    status VARCHAR(12) CHARACTER SET ascii NOT NULL,
    stage VARCHAR(16) CHARACTER SET ascii NULL,
    error_code VARCHAR(128) CHARACTER SET ascii NULL,
    available_at BIGINT NOT NULL,
    lease_until BIGINT NULL,
    attempt_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    UNIQUE KEY uk_knowledge_cleanup (target_build_id),
    KEY ix_knowledge_ready (status, available_at),
    KEY ix_knowledge_lease (status, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 别名请求键亦持久化，避免并发合并后延迟重送误建新任务。
CREATE TABLE knowledge_parse_request (
    knowledge_id BIGINT NOT NULL,
    request_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    job_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (knowledge_id, request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE knowledge_job_attempt (
    attempt_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    job_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    build_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    worker_id VARCHAR(128) CHARACTER SET ascii NOT NULL,
    status VARCHAR(12) CHARACTER SET ascii NOT NULL,
    hard_deadline BIGINT NOT NULL,
    manifest_sha256 CHAR(64) CHARACTER SET ascii NULL,
    chunk_count INT NULL,
    reconcile_at BIGINT NULL,
    KEY ix_knowledge_attempt_job (job_id),
    KEY ix_knowledge_attempt_build (build_id, status),
    KEY ix_knowledge_reconcile (reconcile_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
