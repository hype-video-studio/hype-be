package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioAudio;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class StudioAudioRepository {
	private static final TypeReference<List<StudioAudio.Clip>> CLIPS = new TypeReference<>() {};
	private final StudioAudioMapper db;
	private final ObjectMapper json;

	StudioAudioRepository(StudioAudioMapper db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public List<StudioAudio.Media> media(UUID flow) {
		return db.media(flow.toString()).stream()
				.map(row -> new StudioAudio.Media(
						UUID.fromString(row.id()), row.name(), row.durationFrames())).toList();
	}

	public StudioAudio.Arrangement arrangement(UUID flow) {
		return db.arrangement(flow.toString()).map(row -> new StudioAudio.Arrangement(row.revision(),
						row.keepOriginal(), json.readValue(row.clips(), CLIPS))).orElseGet(StudioAudio.Arrangement::empty);
	}

	@Transactional
	public boolean add(UUID flow, long owner, StudioAudio.Media media) {
		if (db.lockOwned(flow.toString(), owner).isEmpty()) return false;
		int count = db.countMedia(flow.toString());
		if (count >= StudioAudio.MAX_ASSETS) return false;
		db.markEdited(flow.toString());
		return db.add(flow.toString(), media.id().toString(), media.name(), media.durationFrames()) == 1;
	}

	@Transactional
	public Optional<StudioAudio.Arrangement> save(UUID flow, long owner, StudioAudio.Arrangement edit) {
		if (db.lockOwned(flow.toString(), owner).isEmpty()) return Optional.empty();
		var current = arrangement(flow);
		if (current.revision() != edit.revision()) return Optional.empty();
		if (current.keepOriginal().equals(edit.keepOriginal()) && current.clips().equals(edit.clips())) return Optional.of(current);
		var saved = new StudioAudio.Arrangement(current.revision() + 1, edit.keepOriginal(), edit.clips());
		db.save(flow.toString(), saved.revision(), saved.keepOriginal(), json.writeValueAsString(saved.clips()));
		db.markEdited(flow.toString());
		return Optional.of(saved);
	}
}
