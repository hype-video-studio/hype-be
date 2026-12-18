ALTER TABLE flow ADD COLUMN display_name VARCHAR(100) NULL,
    ADD COLUMN edited_at DATETIME(6) NULL,
    ADD INDEX owner_library (user_id, deleted_at, edited_at);
ALTER TABLE flow_studio ADD COLUMN changed_at DATETIME(6) NULL ON UPDATE CURRENT_TIMESTAMP(6);
