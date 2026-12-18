package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class StudioTimelineRepository {
	private record DisabledCaptions(List<StudioTimeline.Caption> cues) {}
	private static final TypeReference<List<StudioTimeline.Clip>> CLIPS = new TypeReference<>() {};
	private static final TypeReference<List<StudioTimeline.Marker>> MARKERS = new TypeReference<>() {};
	private static final TypeReference<List<StudioTimeline.Caption>> CAPTIONS = new TypeReference<>() {};
	private static final TypeReference<List<StudioVisual.Placement>> VISUALS = new TypeReference<>() {};
	private final JdbcClient db;
	private final ObjectMapper json;

	StudioTimelineRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	StudioTimeline.Arrangement arrangement(UUID flow, String source, StudioTimeline.Arrangement original) {
		return db.sql("SELECT revision, clips, markers, captions, visuals FROM studio_picture_timeline WHERE flow_id = :flow AND source_key = :source")
				.param("flow", flow.toString()).param("source", source).query((row, index) -> {
					var storedCaptions = Objects.toString(row.getString("captions"), "null");
					boolean disabled = json.readTree(storedCaptions).isObject();
					var captions = disabled ? json.readValue(storedCaptions, DisabledCaptions.class).cues()
							: json.readValue(storedCaptions, CAPTIONS);
					return new StudioTimeline.Arrangement(row.getLong("revision"), json.readValue(row.getString("clips"), CLIPS),
							json.readValue(row.getString("markers"), MARKERS), captions,
							json.readValue(Objects.toString(row.getString("visuals"), "[]"), VISUALS), !disabled);
				})
				.optional().orElse(original);
	}

	void snapshot(UUID flow, String source, UUID version) {
		db.sql("""
				INSERT INTO studio_picture_timeline (flow_id, source_key, revision, clips, markers, captions, visuals)
				SELECT flow_id, :version, 1, clips, markers, captions, visuals
				FROM studio_picture_timeline WHERE flow_id = :flow AND source_key = :source
				ON DUPLICATE KEY UPDATE source_key = :version
				""").param("flow", flow.toString()).param("source", source).param("version", version.toString()).update();
	}

	@Transactional
	Optional<StudioTimeline.Arrangement> save(UUID flow, long owner, String source,
			StudioTimeline.Arrangement original, StudioTimeline.Arrangement edit) {
		if (db.sql("SELECT id FROM flow WHERE id = :flow AND user_id = :owner AND deleted_at IS NULL FOR UPDATE")
				.param("flow", flow.toString()).param("owner", owner).query(String.class).optional().isEmpty()) return Optional.empty();
		var current = arrangement(flow, source, original);
		if (current.revision() != edit.revision()) return Optional.empty();
		if (current.clips().equals(edit.clips()) && current.markers().equals(edit.markers())
				&& Objects.equals(current.captions(), edit.captions()) && current.visuals().equals(edit.visuals())
				&& Objects.equals(current.captionsEnabled(), edit.captionsEnabled())) return Optional.of(current);
		var saved = new StudioTimeline.Arrangement(current.revision() + 1, edit.clips(), edit.markers(), edit.captions(),
				edit.visuals(), edit.captionsEnabled());
		// Keep the existing list/null representation for enabled tracks and preserve the cues while disabled.
		var captions = Boolean.FALSE.equals(saved.captionsEnabled()) ? new DisabledCaptions(saved.captions()) : saved.captions();
		db.sql("""
				INSERT INTO studio_picture_timeline (flow_id, source_key, revision, clips, markers, captions, visuals)
				VALUES (:flow, :source, :revision, :clips, :markers, :captions, :visuals)
				ON DUPLICATE KEY UPDATE revision = :revision, clips = :clips, markers = :markers, captions = :captions, visuals = :visuals
				""").param("flow", flow.toString()).param("source", source).param("revision", saved.revision())
				.param("clips", json.writeValueAsString(saved.clips())).param("markers", json.writeValueAsString(saved.markers()))
				.param("captions", json.writeValueAsString(captions))
				.param("visuals", json.writeValueAsString(saved.visuals())).update();
		db.sql("UPDATE flow SET edited_at = CURRENT_TIMESTAMP(6) WHERE id = ?").param(flow.toString()).update();
		return Optional.of(saved);
	}
}
