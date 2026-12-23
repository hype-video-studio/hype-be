ALTER TABLE users
    ADD COLUMN video_completed_on DATE NULL,
    ADD COLUMN pending_video CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN video_lease_until DATETIME(6) NULL;

DROP TABLE studio_script_usage;
ALTER TABLE studio_edit_request DROP INDEX idx_edit_day, DROP COLUMN usage_day;
