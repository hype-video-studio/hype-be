-- The studio lineage already has these columns and the studio table.
-- The dev lineage keeps its original V7–V9 and adds only the pieces it is missing.
SET @studio_ddl = IF(
    EXISTS(SELECT 1 FROM information_schema.columns
           WHERE table_schema = DATABASE() AND table_name = 'flow' AND column_name = 'created_at'),
    'SELECT 1', 'ALTER TABLE flow ADD COLUMN created_at DATETIME(6) NULL'
);
PREPARE studio_statement FROM @studio_ddl;
EXECUTE studio_statement;
DEALLOCATE PREPARE studio_statement;

SET @studio_ddl = IF(
    EXISTS(SELECT 1 FROM information_schema.columns
           WHERE table_schema = DATABASE() AND table_name = 'flow' AND column_name = 'deleted_at'),
    'SELECT 1', 'ALTER TABLE flow ADD COLUMN deleted_at DATETIME(6) NULL'
);
PREPARE studio_statement FROM @studio_ddl;
EXECUTE studio_statement;
DEALLOCATE PREPARE studio_statement;

CREATE TABLE IF NOT EXISTS flow_studio (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    status VARCHAR(24) NOT NULL,
    selection JSON NOT NULL,
    script JSON,
    assets JSON,
    error_code VARCHAR(32),
    audio_upload CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    next_run DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    lease_until DATETIME(6),
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    CONSTRAINT fk_studio_flow FOREIGN KEY (flow_id) REFERENCES flow (id),
    INDEX idx_studio_work (status, next_run)
) DEFAULT CHARACTER SET utf8mb4;

ALTER TABLE flow_studio ADD COLUMN script_provider VARCHAR(80) NULL;

CREATE TABLE studio_script_usage (
    owner_id BIGINT NOT NULL,
    usage_day DATE NOT NULL,
    request_count INT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (owner_id, usage_day),
    CONSTRAINT fk_studio_usage_owner FOREIGN KEY (owner_id) REFERENCES users(id)
);
