package com.trendswhat.hypebe.studio.repository;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class RenditionRepository {
	private final JdbcClient db;
	private final ObjectMapper json;

	public RenditionRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public void lock(UUID source, long owner) {
		var locked = db.sql("""
				SELECT f.id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
				WHERE f.id = ? AND f.user_id = ? AND f.deleted_at IS NULL FOR UPDATE
				""").params(source.toString(), owner).query(String.class).optional();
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
		db.sql("""
				INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload)
				VALUES (:flow, :id, :legacy, :selection, :script, :assets, :audio)
				""").param("flow", flow.toString()).param("id", version.toString()).param("legacy", legacy)
				.param("selection", selection).param("script", script).param("assets", assets).param("audio", upload).update();
	}

	public void complete(UUID flow, UUID id) {
		db.sql("""
				UPDATE flow_studio SET status = 'COMPLETE', published_render_id = ?, error_code = NULL,
				    changed_at = CURRENT_TIMESTAMP(6)
				WHERE flow_id = ?
				""").params(id.toString(), flow.toString()).update();
	}

	public void publishOriginal(UUID flow, UUID selected) {
		db.sql("UPDATE flow_studio SET published_render_id = ? WHERE flow_id = ?")
				.params(selected.toString(), flow.toString()).update();
	}
}
