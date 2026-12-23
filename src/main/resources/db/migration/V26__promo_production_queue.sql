ALTER TABLE flow_studio
    ADD COLUMN production_due DATETIME(6) NULL,
    ADD INDEX production_queue (production_due);
