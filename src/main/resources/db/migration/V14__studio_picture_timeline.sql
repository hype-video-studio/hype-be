CREATE TABLE studio_picture_timeline (
    flow_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision BIGINT NOT NULL,
    clips JSON NOT NULL,
    markers JSON NOT NULL,
    PRIMARY KEY (flow_id, source_key),
    FOREIGN KEY (flow_id) REFERENCES flow(id)
) DEFAULT CHARACTER SET utf8mb4;
