CREATE TABLE studio_audio_media (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(160) NOT NULL,
    duration_frames INT UNSIGNED NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (flow_id, id),
    FOREIGN KEY (flow_id) REFERENCES flow(id)
) DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE studio_audio_edit (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    revision BIGINT NOT NULL,
    keep_original BOOLEAN NOT NULL,
    clips JSON NOT NULL,
    FOREIGN KEY (flow_id) REFERENCES flow(id)
) DEFAULT CHARACTER SET utf8mb4;
