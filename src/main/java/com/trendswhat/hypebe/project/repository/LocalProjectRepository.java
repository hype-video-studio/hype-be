package com.trendswhat.hypebe.project.repository;

import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class LocalProjectRepository {
	private final JdbcClient db;
	private final JsonMapper json;

	public LocalProjectRepository(JdbcClient db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public void insert(UUID id, Studio.Selection selection, Studio.Script script) {
		db.sql("""
				INSERT INTO flow_studio (flow_id, status, selection, script, assets, script_provider, changed_at)
				VALUES (?, 'COMPLETE', ?, ?, JSON_ARRAY(), 'local', CURRENT_TIMESTAMP(6))
				""").params(id.toString(), json.writeValueAsString(selection), json.writeValueAsString(script)).update();
	}

	public void copyStoryboard(UUID source, UUID id, String name, Studio.Job job) {
		db.sql("""
				INSERT INTO flow(id, user_id, created_at, display_name, prompt, ideas)
				SELECT ?, user_id, CURRENT_TIMESTAMP(6), ?, prompt, ideas FROM flow WHERE id = ?
				""").params(id.toString(), name, source.toString()).update();
		db.sql("""
				INSERT INTO flow_studio(flow_id, status, selection, script, audio_upload, script_provider, changed_at)
				VALUES (?, 'REVIEW', ?, ?, ?, 'local', CURRENT_TIMESTAMP(6))
				""").params(id.toString(), json.writeValueAsString(job.selection().withoutScore()),
						json.writeValueAsString(job.script()), job.audioUpload()).update();
	}
}
