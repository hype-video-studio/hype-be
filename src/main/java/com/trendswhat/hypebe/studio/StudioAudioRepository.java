package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class StudioAudioRepository {
	private static final TypeReference<List<StudioAudio.Clip>> CLIPS = new TypeReference<>() {};
	private final JdbcClient db;
	private final ObjectMapper json;

	StudioAudioRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	List<StudioAudio.Media> media(UUID flow) {
		return db.sql("SELECT id, name, duration_frames FROM studio_audio_media WHERE flow_id = :flow ORDER BY created_at, id")
				.param("flow", flow.toString()).query((row, index) -> new StudioAudio.Media(
						UUID.fromString(row.getString("id")), row.getString("name"), row.getInt("duration_frames"))).list();
	}

	StudioAudio.Arrangement arrangement(UUID flow) {
		return db.sql("SELECT revision, keep_original, clips FROM studio_audio_edit WHERE flow_id = :flow")
				.param("flow", flow.toString()).query((row, index) -> new StudioAudio.Arrangement(row.getLong("revision"),
						row.getBoolean("keep_original"), json.readValue(row.getString("clips"), CLIPS)))
				.optional().orElseGet(StudioAudio.Arrangement::empty);
	}

	@Transactional
	boolean add(UUID flow, long owner, StudioAudio.Media media) {
		if (!lockOwnedFlow(flow, owner)) return false;
		int count = db.sql("SELECT COUNT(*) FROM studio_audio_media WHERE flow_id = :flow")
				.param("flow", flow.toString()).query(Integer.class).single();
		if (count >= StudioAudio.MAX_ASSETS) return false;
		db.sql("UPDATE flow SET edited_at = CURRENT_TIMESTAMP(6) WHERE id = ?").param(flow.toString()).update();
		return db.sql("INSERT INTO studio_audio_media (flow_id, id, name, duration_frames) VALUES (:flow, :id, :name, :duration)")
				.param("flow", flow.toString()).param("id", media.id().toString())
				.param("name", media.name()).param("duration", media.durationFrames()).update() == 1;
	}

	@Transactional
	Optional<StudioAudio.Arrangement> save(UUID flow, long owner, StudioAudio.Arrangement edit) {
		if (!lockOwnedFlow(flow, owner)) return Optional.empty();
		var current = arrangement(flow);
		if (current.revision() != edit.revision()) return Optional.empty();
		if (current.keepOriginal().equals(edit.keepOriginal()) && current.clips().equals(edit.clips())) return Optional.of(current);
		var saved = new StudioAudio.Arrangement(current.revision() + 1, edit.keepOriginal(), edit.clips());
		db.sql("""
				INSERT INTO studio_audio_edit (flow_id, revision, keep_original, clips) VALUES (:flow, :revision, :keep, :clips)
				ON DUPLICATE KEY UPDATE revision = :revision, keep_original = :keep, clips = :clips
				""").param("flow", flow.toString()).param("revision", saved.revision()).param("keep", saved.keepOriginal())
				.param("clips", json.writeValueAsString(saved.clips())).update();
		db.sql("UPDATE flow SET edited_at = CURRENT_TIMESTAMP(6) WHERE id = ?").param(flow.toString()).update();
		return Optional.of(saved);
	}

	private boolean lockOwnedFlow(UUID flow, long owner) {
		return db.sql("SELECT id FROM flow WHERE id = :flow AND user_id = :owner AND deleted_at IS NULL FOR UPDATE")
				.param("flow", flow.toString()).param("owner", owner).query(String.class).optional().isPresent();
	}
}
