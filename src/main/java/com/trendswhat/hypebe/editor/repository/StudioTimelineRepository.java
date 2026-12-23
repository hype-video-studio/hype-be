package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class StudioTimelineRepository {
	private record DisabledCaptions(List<StudioTimeline.Caption> cues) {}
	// Preserve the legacy clip array for unchanged 30-second portrait projects.
	private record Sequence(List<StudioTimeline.Clip> clips, Integer durationFrames, StudioTimeline.Canvas canvas) {}
	private static final TypeReference<List<StudioTimeline.Clip>> CLIPS = new TypeReference<>() {};
	private static final TypeReference<List<StudioTimeline.Marker>> MARKERS = new TypeReference<>() {};
	private static final TypeReference<List<StudioTimeline.Caption>> CAPTIONS = new TypeReference<>() {};
	private static final TypeReference<List<StudioVisual.Placement>> VISUALS = new TypeReference<>() {};
	private final StudioTimelineMapper db;
	private final ObjectMapper json;

	StudioTimelineRepository(StudioTimelineMapper db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public StudioTimeline.Arrangement arrangement(UUID flow, String source, StudioTimeline.Arrangement original) {
		return db.arrangement(flow.toString(), source)
				.map(row -> {
					var storedCaptions = Objects.toString(row.captions(), "null");
					boolean disabled = json.readTree(storedCaptions).isObject();
					var captions = disabled ? json.readValue(storedCaptions, DisabledCaptions.class).cues()
							: json.readValue(storedCaptions, CAPTIONS);
					var raw = row.clips();
					var sequence = json.readTree(raw).isObject() ? json.readValue(raw, Sequence.class)
							: new Sequence(json.readValue(raw, CLIPS), null, null);
					return new StudioTimeline.Arrangement(row.revision(), sequence.clips(),
							json.readValue(row.markers(), MARKERS), captions,
							json.readValue(Objects.toString(row.visuals(), "[]"), VISUALS), !disabled,
							sequence.durationFrames(), sequence.canvas());
				}).orElse(original);
	}

	public void snapshot(UUID flow, String source, UUID version) {
		db.snapshot(flow.toString(), source, version.toString());
	}

	@Transactional
	public Optional<StudioTimeline.Arrangement> save(UUID flow, long owner, String source,
			StudioTimeline.Arrangement original, StudioTimeline.Arrangement edit) {
		if (db.lockOwned(flow.toString(), owner).isEmpty()) return Optional.empty();
		var current = arrangement(flow, source, original);
		if (current.revision() != edit.revision()) return Optional.empty();
		if (current.equals(edit)) return Optional.of(current);
		var saved = edit.withRevision(current.revision() + 1);
		var clips = edit.durationFrames() == null && edit.canvas() == null ? saved.clips()
				: new Sequence(saved.clips(), saved.durationFrames(), saved.canvas());
		// Keep the existing list/null representation for enabled tracks and preserve the cues while disabled.
		var captions = Boolean.FALSE.equals(saved.captionsEnabled()) ? new DisabledCaptions(saved.captions()) : saved.captions();
		db.save(
				flow.toString(),
				source,
				saved.revision(),
				json.writeValueAsString(clips),
				json.writeValueAsString(saved.markers()),
				json.writeValueAsString(captions),
				json.writeValueAsString(saved.visuals()));
		db.markEdited(flow.toString());
		return Optional.of(saved);
	}
}
