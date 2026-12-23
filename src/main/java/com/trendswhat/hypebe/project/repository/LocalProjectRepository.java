package com.trendswhat.hypebe.project.repository;

import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class LocalProjectRepository {
	private final LocalProjectMapper db;
	private final JsonMapper json;

	public LocalProjectRepository(LocalProjectMapper db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public void insert(UUID id, Studio.Selection selection, Studio.Script script) {
		db.insert(id.toString(), json.writeValueAsString(selection), json.writeValueAsString(script));
	}

	public void copyStoryboard(UUID source, UUID id, String name, Studio.Job job) {
		db.copyStoryboard(id.toString(), name, source.toString());
		db.insertStoryboard(
				id.toString(),
				json.writeValueAsString(job.selection().withoutScore()),
				json.writeValueAsString(job.script()),
				job.audioUpload());
	}
}
