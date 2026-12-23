ALTER TABLE flow
    ADD COLUMN planning_token CHAR(36) NULL,
    ADD COLUMN planning_until DATETIME(6) NULL;
