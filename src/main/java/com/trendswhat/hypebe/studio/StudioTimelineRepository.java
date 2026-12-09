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
class StudioTimelineRepository {
	private static final TypeReference<List<StudioTimeline.Clip>> CLIPS = new TypeReference<>() {};
	private static final TypeReference<List<StudioTimeline.Marker>> MARKERS = new TypeReference<>() {};
	private final JdbcClient db;
	private final ObjectMapper json;

	StudioTimelineRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	StudioTimeline.Arrangement arrangement(UUID flow, String source, StudioTimeline.Arrangement original) {
		return db.sql("SELECT revision, clips, markers FROM studio_picture_timeline WHERE flow_id = :flow AND source_key = :source")
				.param("flow", flow.toString()).param("source", source).query((row, index) ->
						new StudioTimeline.Arrangement(row.getLong("revision"), json.readValue(row.getString("clips"), CLIPS),
								json.readValue(row.getString("markers"), MARKERS)))
				.optional().orElse(original);
	}

	@Transactional
	Optional<StudioTimeline.Arrangement> save(UUID flow, long owner, String source,
			StudioTimeline.Arrangement original, StudioTimeline.Arrangement edit) {
		if (db.sql("SELECT id FROM flow WHERE id = :flow AND user_id = :owner AND deleted_at IS NULL FOR UPDATE")
				.param("flow", flow.toString()).param("owner", owner).query(String.class).optional().isEmpty()) return Optional.empty();
		var current = arrangement(flow, source, original);
		if (current.revision() != edit.revision()) return Optional.empty();
		if (current.clips().equals(edit.clips()) && current.markers().equals(edit.markers())) return Optional.of(current);
		var saved = new StudioTimeline.Arrangement(current.revision() + 1, edit.clips(), edit.markers());
		db.sql("""
				INSERT INTO studio_picture_timeline (flow_id, source_key, revision, clips, markers)
				VALUES (:flow, :source, :revision, :clips, :markers)
				ON DUPLICATE KEY UPDATE revision = :revision, clips = :clips, markers = :markers
				""").param("flow", flow.toString()).param("source", source).param("revision", saved.revision())
				.param("clips", json.writeValueAsString(saved.clips())).param("markers", json.writeValueAsString(saved.markers())).update();
		return Optional.of(saved);
	}
}
