package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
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

/** Private staged inputs are only exposed as a project once the final movie is validated. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalRenditions {
	private final JdbcClient db;
	private final ObjectMapper json;
	private final StudioFiles files;
	private final StudioRepository projects;

	LocalRenditions(JdbcClient db, ObjectMapper json, StudioFiles files, StudioRepository projects) {
		this.db = db;
		this.json = json;
		this.files = files;
		this.projects = projects;
	}

	record Original(UUID source, String prompt, Studio.Selection selection, Studio.Script script, String audioUpload) {
		Original(Studio.Job job) { this(job.id(), job.prompt(), job.selection(), job.script(), job.audioUpload()); }
	}

	Studio.Job eligible(UUID source, long owner) {
		var job = projects.find(source, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (!job.canGenerateShots())
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		return job;
	}

	@Transactional(rollbackFor = IOException.class)
	Studio.Job stage(UUID source, long owner, UUID id, String revision) throws IOException {
		var locked = db.sql("""
				SELECT f.id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
				WHERE f.id = ? AND f.user_id = ? AND f.deleted_at IS NULL FOR UPDATE
				""").params(source.toString(), owner).query(String.class).optional();
		if (locked.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var job = eligible(source, owner);
		if (!job.generationRevision().equals(revision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		stageFiles(job, id);
		return job;
	}

	// Both approval transactions lock the project first. A legacy version has its own
	// database id but still points to video.mp4 rather than video-{id}.mp4.
	void stageFiles(Studio.Job job, UUID id) throws IOException {
		UUID render = null;
		if (job.publishedRenderId() != null) {
			var version = projects.findVersion(job.id(), job.publishedRenderId())
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
			if (!Objects.equals(version.script(), job.script()) || !Objects.equals(version.selection(), job.selection())
					|| !Objects.equals(version.audioUpload(), job.audioUpload()))
				throw new ResponseStatusException(HttpStatus.CONFLICT);
			if (!version.legacy()) render = version.id();
		}
		files.stageRendition(job, id, render);
	}

	@Transactional(rollbackFor = IOException.class)
	void publish(UUID id, long owner, Original original, String label, Path ready, Path target) throws IOException {
		String displayName = original.script().title();
		String suffix = " · " + label;
		int limit = 100 - suffix.length();
		if (displayName.length() > limit)
			displayName = displayName.substring(0, Character.isHighSurrogate(displayName.charAt(limit - 1)) ? limit - 1 : limit);
		int inserted = db.sql("""
				INSERT INTO flow (id, user_id, created_at, display_name, prompt, ideas)
				SELECT ?, user_id, CURRENT_TIMESTAMP(6), ?, ?, ideas FROM flow
				WHERE id = ? AND user_id = ? AND deleted_at IS NULL
				""").params(id.toString(), displayName + suffix, original.prompt(), original.source().toString(), owner).update();
		if (inserted != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		// Replacing cuts in a finished movie copies its sound. A fresh render has no automatic score.
		var selection = Files.isRegularFile(files.originalFootage(id)) ? original.selection() : original.selection().withoutScore();
		db.sql("""
				INSERT INTO flow_studio(flow_id, status, selection, script, assets, audio_upload, script_provider, changed_at)
				VALUES (:id, 'COMPLETE', :selection, :script, JSON_ARRAY(), :audio, 'local', CURRENT_TIMESTAMP(6))
				""").param("id", id.toString()).param("selection", json.writeValueAsString(selection))
				.param("script", json.writeValueAsString(original.script())).param("audio", original.audioUpload()).update();
		Files.move(ready, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override public void afterCommit() {
				try { Files.deleteIfExists(files.originalFootage(id)); } catch (IOException ignored) {}
				try { Files.deleteIfExists(files.originalMaster(id)); } catch (IOException ignored) {}
			}
		});
	}
}
