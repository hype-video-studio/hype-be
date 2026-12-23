-- User-confirmed jobs are separate from the local project and its render queue.
-- No credentials or signed media URLs belong in this table.
CREATE TABLE studio_external_video (
    sequence_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    source_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    snapshot JSON NOT NULL,
    phase VARCHAR(16) NOT NULL,
    position_idx SMALLINT NOT NULL DEFAULT 0,
    revision BIGINT NOT NULL DEFAULT 0,
    ticket VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NULL,
    error_code VARCHAR(32) NULL,
    touched_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY external_approval (source_id, request_id),
    INDEX external_latest (source_id, sequence_id),
    FOREIGN KEY (source_id) REFERENCES flow(id)
) DEFAULT CHARACTER SET utf8mb4;
