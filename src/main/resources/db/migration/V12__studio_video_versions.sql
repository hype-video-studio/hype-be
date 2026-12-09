ALTER TABLE flow_studio
    ADD COLUMN render_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    ADD COLUMN published_render_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    ADD COLUMN replaced_segments JSON;

CREATE TABLE studio_video_version (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legacy BOOLEAN NOT NULL,
    selection JSON NOT NULL,
    script JSON NOT NULL,
    assets JSON NOT NULL,
    audio_upload CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    replaced_segments JSON,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (flow_id, id),
    CONSTRAINT fk_studio_video_version FOREIGN KEY (flow_id) REFERENCES flow_studio (flow_id)
) DEFAULT CHARACTER SET utf8mb4;
