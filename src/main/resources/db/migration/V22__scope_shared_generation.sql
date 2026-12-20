-- Only the first provider draft is trusted. Edits and retries never replace it.
ALTER TABLE flow_studio ADD COLUMN provider_draft JSON NULL;

-- Existing per-account, per-UTC-day record. Keep local and cached planning free.
ALTER TABLE studio_script_usage ADD COLUMN idea_count INT UNSIGNED NOT NULL DEFAULT 0;
