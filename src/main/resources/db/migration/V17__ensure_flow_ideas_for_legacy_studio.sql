-- Older studio databases used V8 for project timestamps. Dev databases used it for ideas.
SET @studio_ddl = IF(
    EXISTS(SELECT 1 FROM information_schema.columns
           WHERE table_schema = DATABASE() AND table_name = 'flow' AND column_name = 'ideas'),
    'SELECT 1', 'ALTER TABLE flow ADD COLUMN ideas JSON NULL'
);
PREPARE studio_statement FROM @studio_ddl;
EXECUTE studio_statement;
DEALLOCATE PREPARE studio_statement;
