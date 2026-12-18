-- The files are already cached in the workspace. A snapshot only contains the editor decisions.
CREATE TABLE studio_export_history (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    saved_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    snapshot JSON NOT NULL,
    PRIMARY KEY (flow_id, id),
    INDEX export_order (flow_id, saved_at, id),
    FOREIGN KEY (flow_id) REFERENCES flow(id)
) DEFAULT CHARACTER SET utf8mb4;
