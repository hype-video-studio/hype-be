CREATE TABLE flow_studio (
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
