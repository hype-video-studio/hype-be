package com.trendswhat.hypebe.studio;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class StudioRepository {
	private static final TypeReference<List<Studio.Asset>> ASSETS = new TypeReference<>() {};
	private final JdbcClient db;
	private final ObjectMapper json;

	StudioRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	Optional<Studio.Job> find(UUID id, long owner) {
		return db.sql("""
				SELECT f.id, f.prompt, s.* FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.id = :id AND f.user_id = :owner AND f.deleted_at IS NULL
				""").param("id", id.toString()).param("owner", owner).query(this::job).optional();
	}

	@Transactional
	void requestScript(UUID id, long owner, Studio.Selection selection) {
		db.sql("""
				INSERT INTO flow_studio (flow_id, status, selection)
				SELECT id, 'SCRIPT_PENDING', :selection FROM flow
				WHERE id = :id AND user_id = :owner AND deleted_at IS NULL
				ON DUPLICATE KEY UPDATE flow_id = flow_studio.flow_id
				""").param("id", id.toString()).param("owner", owner)
				.param("selection", json.writeValueAsString(selection)).update();
		db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.selection = :selection, s.status = 'SCRIPT_PENDING', s.next_run = CURRENT_TIMESTAMP(6),
				    s.error_code = NULL, s.lease_until = NULL, s.lease_token = NULL
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL AND s.status = 'SCRIPT_FAILED'
				""").param("id", id.toString()).param("owner", owner)
				.param("selection", json.writeValueAsString(selection)).update();
	}

	boolean requestVideo(Studio.Job job, long owner, List<Studio.Asset> assets) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.status = 'VIDEO_PENDING', s.assets = :assets, s.next_run = CURRENT_TIMESTAMP(6),
				    s.error_code = NULL, s.lease_until = NULL, s.lease_token = NULL
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL
				  AND s.status = :status AND s.audio_upload <=> :upload
				  AND s.script = CAST(:previous AS JSON)
				""").param("id", job.id().toString()).param("owner", owner)
				.param("previous", job.savedScript())
				.param("status", job.status().name()).param("upload", job.audioUpload()).param("assets", json.writeValueAsString(assets)).update() == 1;
	}

	boolean updateScript(Studio.Job job, long owner, Studio.Script script) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.script = :script, s.status = 'REVIEW', s.assets = NULL, s.error_code = NULL
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL AND s.status = :status
				  AND s.script = CAST(:previous AS JSON) AND s.assets <=> CAST(:assets AS JSON)
				""").param("script", json.writeValueAsString(script)).param("previous", job.savedScript())
				.param("assets", job.assets().isEmpty() ? null : json.writeValueAsString(job.assets()))
				.param("id", job.id().toString()).param("owner", owner).param("status", job.status().name()).update() == 1;
	}

	boolean updateAudio(Studio.Job job, long owner, String upload) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.audio_upload = :upload
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL
				  AND s.status IN ('REVIEW', 'VIDEO_FAILED')
				  AND s.audio_upload <=> :previous
				""").param("upload", upload).param("id", job.id().toString())
				.param("owner", owner).param("previous", job.audioUpload()).update() == 1;
	}

	Optional<Studio.Job> claim() {
		var id = db.sql("""
				SELECT s.flow_id FROM flow_studio s JOIN flow f ON f.id = s.flow_id
				WHERE f.deleted_at IS NULL AND s.status IN ('SCRIPT_PENDING', 'VIDEO_PENDING')
				  AND s.next_run <= CURRENT_TIMESTAMP(6)
				  AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
				ORDER BY s.next_run, s.flow_id LIMIT 1
				""").query(String.class).optional();
		if (id.isEmpty()) return Optional.empty();
		var token = UUID.randomUUID().toString();
		if (db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.lease_token = :token, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.status IN ('SCRIPT_PENDING', 'VIDEO_PENDING')
				  AND s.next_run <= CURRENT_TIMESTAMP(6)
				  AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
				""").param("token", token).param("id", id.get()).update() == 0) return Optional.empty();
		return db.sql("""
				SELECT f.id, f.prompt, s.* FROM flow_studio s JOIN flow f ON f.id = s.flow_id
				WHERE s.flow_id = :id AND s.lease_token = :token AND f.deleted_at IS NULL
				""").param("id", id.get()).param("token", token).query(this::job).optional();
	}

	boolean checkpoint(Studio.Job job, List<Studio.Asset> assets) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.assets = :assets, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
				WHERE s.flow_id = :id AND f.deleted_at IS NULL
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("assets", json.writeValueAsString(assets)).param("id", job.id().toString())
				.param("token", job.leaseToken()).update() == 1;
	}

	boolean checkpointScript(Studio.Job job, Studio.Script script) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.script = :script, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.status = 'SCRIPT_PENDING'
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("script", json.writeValueAsString(script)).param("id", job.id().toString())
				.param("token", job.leaseToken()).update() == 1;
	}

	void finish(Studio.Job job, Studio.Status status, Studio.Script script, String error, int delaySeconds) {
		db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.status = :status, s.script = :script, s.error_code = :error,
				    s.next_run = TIMESTAMPADD(SECOND, :delay, CURRENT_TIMESTAMP(6)),
				    s.lease_token = NULL, s.lease_until = NULL
				WHERE s.flow_id = :id AND f.deleted_at IS NULL
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("status", status.name()).param("script", script == null ? null : json.writeValueAsString(script))
				.param("error", error).param("delay", delaySeconds).param("id", job.id().toString())
				.param("token", job.leaseToken()).update();
	}

	private Studio.Job job(ResultSet row, int rowNumber) throws SQLException {
		var status = row.getString("status");
		var selection = row.getString("selection");
		var script = row.getString("script");
		var assets = row.getString("assets");
		return new Studio.Job(UUID.fromString(row.getString("id")), row.getString("prompt"),
				status == null ? null : Studio.Status.valueOf(status),
				selection == null ? null : json.readValue(selection, Studio.Selection.class),
				script == null ? null : json.readValue(script, Studio.Script.class),
				assets == null ? List.of() : json.readValue(assets, ASSETS),
				row.getString("error_code"), row.getString("lease_token"), row.getString("audio_upload"), script);
	}
}
