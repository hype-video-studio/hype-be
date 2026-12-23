package com.trendswhat.hypebe.studio.repository;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class RenditionRepository {
	private final RenditionMapper db;
	private final ObjectMapper json;

	public RenditionRepository(RenditionMapper db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public void lock(UUID source, long owner) {
		var locked = db.lock(source.toString(), owner);
		if (locked.isEmpty()) throw DomainException.missing();
	}

	public void insertOriginal(UUID flow, UUID version, Studio.Job current) {
		insert(flow, version, true, current.savedSelection(), current.savedScript(),
				json.writeValueAsString(current.assets()), current.audioUpload());
	}

	public void insertRender(UUID flow, UUID version, Studio.Selection selection, Studio.Script script, String upload) {
		insert(flow, version, false, json.writeValueAsString(selection), json.writeValueAsString(script), "[]", upload);
	}

	private void insert(UUID flow, UUID version, boolean legacy, String selection, String script, String assets, String upload) {
		db.insert(flow.toString(), version.toString(), legacy, selection, script, assets, upload);
	}

	public void complete(UUID flow, UUID id) {
		db.complete(id.toString(), flow.toString());
	}

	public void publishOriginal(UUID flow, UUID selected) {
		db.publishOriginal(selected.toString(), flow.toString());
	}
}
