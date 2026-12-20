package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Publishes an isolated local render as a selectable version of its source project. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalRenditions {
	private final JdbcClient db;
	private final ObjectMapper json;
	private final StudioFiles files;
	private final StudioRepository projects;
	private final StudioTimelineRepository timelines;
	private final LocalMusic music;

	LocalRenditions(JdbcClient db, ObjectMapper json, StudioFiles files, StudioRepository projects,
			StudioTimelineRepository timelines, LocalMusic music) {
		this.music = music;
		this.db = db;
		this.json = json;
		this.files = files;
		this.projects = projects;
		this.timelines = timelines;
	}

	record Original(UUID source, Studio.Selection selection, Studio.Script script, String audioUpload) {
		Original(Studio.Job job) { this(job.id(), job.selection(), job.script(), job.audioUpload()); }
	}

	// The published snapshot can differ from the last worker attempt or the initial storyboard.
	Studio.Job source(Studio.Job job) {
		if (job.publishedRenderId() == null) return job;
		var version = published(job);
		return new Studio.Job(job.id(), job.prompt(), job.status(), version.selection(), version.script(), version.assets(),
				job.errorCode(), job.leaseToken(), version.audioUpload(), job.savedScript(), job.savedAssets(),
				job.scriptProvider(), job.savedSelection(), job.renderId(), job.publishedRenderId(), job.replacedSegments());
	}

	private Studio.Version published(Studio.Job job) {
		return projects.findVersion(job.id(), job.publishedRenderId()).orElseThrow(LocalRenditions::conflict);
	}

	Studio.Job eligible(UUID source, long owner) {
		var job = source(find(source, owner));
		if (!job.canGenerateShots()) throw conflict();
		return job;
	}

	private Studio.Job find(UUID source, long owner) {
		return projects.find(source, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	private void lock(UUID source, long owner) {
		var locked = db.sql("""
				SELECT f.id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
				WHERE f.id = ? AND f.user_id = ? AND f.deleted_at IS NULL FOR UPDATE
				""").params(source.toString(), owner).query(String.class).optional();
		if (locked.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
	}

	@Transactional(rollbackFor = IOException.class)
	Studio.Job stage(UUID source, long owner, UUID id, String revision) throws IOException {
		lock(source, owner);
		var job = eligible(source, owner);
		if (!job.generationRevision().equals(revision)) throw conflict();
		stageFiles(job, id);
		return job;
	}

	// Both approval transactions hold the source lock. Resolve the selected preview
	// under that lock and retain its timeline key with the staged inputs.
	void stageFiles(Studio.Job job, UUID id) throws IOException {
		Studio.Version base = job.publishedRenderId() == null ? null : published(job);
		var render = base == null || base.legacy() ? null : base.id();
		files.stageRendition(job, id, render);
		if (job.status() == Studio.Status.COMPLETE) {
			Files.writeString(files.renditionTimeline(id), base == null ? "legacy" : StudioTimeline.sourceKey(base));
		}
	}

	private Path score(UUID id) {
		return files.video(id).resolveSibling("score.mp3");
	}

	// A completed movie already carries its soundtrack. For a first render keep the new local
	// score in the private staging directory so an assembly retry does not regenerate it.
	Path soundtrack(UUID id, Original original) throws IOException, InterruptedException {
		if (original.audioUpload() != null) return files.audio(id, original.audioUpload());
		if (original.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL
				|| !LocalMusic.supports(original.script().musicStyle()) || Files.isRegularFile(files.originalFootage(id)))
			return null;
		var output = score(id);
		if (!Files.isRegularFile(output)) {
			var track = music.compose(original.script().musicStyle(), false);
			var staged = Files.createTempFile(output.getParent(), "score-", ".mp3");
			try {
				Files.write(staged, track);
				Files.move(staged, output, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
			} finally {
				Files.deleteIfExists(staged);
			}
		}
		return output;
	}

	@Transactional(rollbackFor = IOException.class)
	void publish(UUID id, long owner, Original original, Path ready) throws IOException {
		var flow = original.source();
		lock(flow, owner);
		var current = find(flow, owner);
		if (!source(current).canGenerateShots()) throw conflict();

		// First promotion of a completed, unversioned movie keeps its existing path and state.
		var selected = current.publishedRenderId();
		boolean firstMovie = selected == null && current.status() != Studio.Status.COMPLETE;
		// A slow first render must not finalize a storyboard edited in another tab after approval.
		if (firstMovie && !original.equals(new Original(current))) throw conflict();
		if (selected == null && !firstMovie) {
			if (!Files.isRegularFile(files.video(flow))) throw new IOException("Missing original");
			selected = UUID.randomUUID();
			insert(flow, selected, true, current.savedSelection(), current.savedScript(),
					json.writeValueAsString(current.assets()), current.audioUpload());
		}

		var selection = Files.isRegularFile(files.originalFootage(id)) || Files.isRegularFile(score(id)) || original.audioUpload() != null
				? original.selection() : original.selection().withoutScore();
		var linked = new ArrayList<Path>();
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override public void afterCompletion(int status) {
				if (status != STATUS_ROLLED_BACK) return;
				for (var file : linked.reversed()) {
					try { Files.deleteIfExists(file); } catch (IOException ignored) {}
				}
			}
		});
		files.linkRendition(flow, id, ready, original.script(), original.audioUpload(), linked);
		insert(flow, id, false, json.writeValueAsString(selection), json.writeValueAsString(original.script()),
				"[]", original.audioUpload());

		var stagedTimeline = files.renditionTimeline(id);
		if (Files.isRegularFile(stagedTimeline)) {
			timelines.snapshot(flow, Files.readString(stagedTimeline), id);
		}

		if (firstMovie) {
			db.sql("""
					UPDATE flow_studio SET status = 'COMPLETE', published_render_id = ?, error_code = NULL,
					    changed_at = CURRENT_TIMESTAMP(6)
					WHERE flow_id = ?
					""").params(id.toString(), flow.toString()).update();
		} else if (current.publishedRenderId() == null) {
			db.sql("UPDATE flow_studio SET published_render_id = ? WHERE flow_id = ?")
					.params(selected.toString(), flow.toString()).update();
		}
	}

	private void insert(UUID flow, UUID version, boolean legacy, String selection, String script, String assets, String upload) {
		db.sql("""
				INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload)
				VALUES (:flow, :id, :legacy, :selection, :script, :assets, :audio)
				""").param("flow", flow.toString()).param("id", version.toString()).param("legacy", legacy)
				.param("selection", selection).param("script", script).param("assets", assets).param("audio", upload).update();
	}

	private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }
}
