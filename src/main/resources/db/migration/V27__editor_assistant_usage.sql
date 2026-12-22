-- Count editing suggestions independently of production. Never store chat text or media.
CREATE TABLE studio_edit_request (
    owner_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    usage_day DATE NOT NULL,
    PRIMARY KEY (owner_id, request_id),
    INDEX idx_edit_day (owner_id, usage_day),
    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE
);
