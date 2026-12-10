ALTER TABLE studio_picture_timeline ADD COLUMN visuals JSON NULL;

CREATE TABLE studio_visual_media (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(140) NOT NULL,
    kind VARCHAR(12) NOT NULL,
    duration_frames INT UNSIGNED NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (flow_id, id),
    CONSTRAINT fk_studio_visual_media_flow FOREIGN KEY (flow_id) REFERENCES flow(id) ON DELETE CASCADE
) DEFAULT CHARACTER SET utf8mb4;
