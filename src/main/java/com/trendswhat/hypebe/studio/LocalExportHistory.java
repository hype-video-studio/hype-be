package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalExportHistory {
	record Snapshot(String video, UUID picture, StudioTimeline.Arrangement timeline, StudioAudio.Arrangement audio,
			boolean captions, boolean burned, String credits, EditorResolution resolution) {}
	record Entry(String id, String video, long savedAt, int shots, int music, boolean captions, boolean burned,
			EditorResolution resolution) {}
	record Page(List<Entry> items, boolean more) {}
	private static final int PAGE = 8;
	private final JdbcClient db;
	private final ObjectMapper json;
	private final StudioRepository jobs;
	private final StudioFiles files;
	private final ProjectCopies copies;
	private final StudioTimelineRepository timelines;
	private final StudioAudioRepository audio;

	LocalExportHistory(JdbcClient db, ObjectMapper json, StudioRepository jobs, StudioFiles files, ProjectCopies copies,
			StudioTimelineRepository timelines, StudioAudioRepository audio) {
		this.db = db;
		this.json = json;
		this.jobs = jobs;
		this.files = files;
		this.copies = copies;
		this.timelines = timelines;
		this.audio = audio;
	}

	String remember(UUID flow, long owner, Studio.Version source, StudioTimeline.Arrangement timeline,
			StudioAudio.Arrangement edit, String video, boolean captions, boolean burned, EditorResolution resolution) throws java.io.IOException {
		var snapshot = new Snapshot(video, source.id(), timeline, edit, captions, captions && burned,
				StudioExportBundle.credits(source.script()), resolution);
		var bytes = json.writeValueAsBytes(snapshot);
		String id = Studio.digest(bytes);
		db.sql("""
				INSERT INTO studio_export_history (flow_id,id,snapshot)
				SELECT id,:id,:data FROM flow WHERE id=:flow AND user_id=:owner AND deleted_at IS NULL
				ON DUPLICATE KEY UPDATE saved_at=CURRENT_TIMESTAMP(6)
				""").param("flow", flow.toString()).param("owner", owner).param("id", id)
				.param("data", new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).update();
		return id;
	}

	Page list(UUID flow, long owner, int page) {
		if (page < 1 || page > 10000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		if (jobs.find(flow, owner).isEmpty()) throw missing();
		var rows = db.sql("""
				SELECT id, UNIX_TIMESTAMP(saved_at)*1000 AS stamp, snapshot
				FROM studio_export_history WHERE flow_id=? ORDER BY saved_at DESC, id DESC LIMIT ? OFFSET ?
				""").params(flow.toString(), PAGE + 1, (page - 1) * PAGE).query((row, index) -> {
					var state = json.readValue(row.getString("snapshot"), Snapshot.class);
					return new Entry(row.getString("id"), state.video(), row.getLong("stamp"), state.timeline().clips().size(),
							(int) state.audio().clips().stream().filter(c -> !c.muted() && c.volume() > 0).count(),
							state.captions(), state.burned(), EditorResolution.orHD(state.resolution()));
				}).list();
		return new Page(rows.stream().limit(PAGE).toList(), rows.size() > PAGE);
	}

	Snapshot load(UUID flow, long owner, String id) {
		if (!id.matches("[0-9a-f]{64}")) throw missing();
		return db.sql("""
				SELECT h.snapshot FROM studio_export_history h JOIN flow f ON f.id=h.flow_id
				WHERE h.flow_id=? AND h.id=? AND f.user_id=? AND f.deleted_at IS NULL
				""").params(flow.toString(), id, owner)
				.query((row, index) -> json.readValue(row.getString("snapshot"), Snapshot.class))
				.optional().orElseThrow(LocalExportHistory::missing);
	}

	@Transactional
	UUID restore(UUID flow, long owner, String id, String name) {
		var snapshot = load(flow, owner, id);
		var job = jobs.find(flow, owner).orElseThrow(LocalExportHistory::missing);
		var source = StudioTimelineController.pictureSource(jobs, job, snapshot.picture());
		if (!Files.isRegularFile(files.video(flow, source.legacy() ? null : source.id()))) throw missing();
		var copy = copies.create(flow, owner, name);
		if (source.id() != null && !source.id().equals(job.publishedRenderId())
				&& !jobs.publish(jobs.find(copy, owner).orElseThrow(), owner, source.id())) throw conflict();
		var key = StudioTimeline.sourceKey(source);
		var original = StudioTimeline.original(StudioTimeline.sourceCuts(source));
		var current = timelines.arrangement(copy, key, original);
		var timeline = snapshot.timeline();
		timelines.save(copy, owner, key, original, new StudioTimeline.Arrangement(current.revision(), timeline.clips(),
				timeline.markers(), timeline.captions(), timeline.visuals(), timeline.captionsEnabled()))
				.orElseThrow(LocalExportHistory::conflict);
		audio.save(copy, owner, new StudioAudio.Arrangement(audio.arrangement(copy).revision(),
				snapshot.audio().keepOriginal(), snapshot.audio().clips())).orElseThrow(LocalExportHistory::conflict);
		return copy;
	}

	private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
	private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }
}
