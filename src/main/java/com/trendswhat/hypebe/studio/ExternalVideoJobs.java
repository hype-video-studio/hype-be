package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static com.trendswhat.hypebe.studio.ExternalVideoPlan.*;

@Repository
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class ExternalVideoJobs {
	enum Phase {
		READY, SUBMITTING, WAITING, POLLING, PARTIAL, ASSEMBLE, COMPOSING, COMPLETE, FAILED, UNKNOWN, CLOSED;

		boolean active() { return this != COMPLETE && this != FAILED && this != CLOSED; }
		boolean locked() { return this == SUBMITTING || this == POLLING || this == COMPOSING; }

		// A read or a local encode can be repeated. A lost paid POST must never be replayed.
		Phase afterInterruption() {
			return switch (this) {
				case SUBMITTING -> UNKNOWN;
				case POLLING -> WAITING;
				case COMPOSING -> ASSEMBLE;
				default -> this;
			};
		}
	}

	record Status(UUID id, Phase phase, long version, int finished, String ticket, String error,
			String model, List<Cut> cuts, int usdMillis, String approval) {}
	record Menu(Quote quote, Status latest) {}
	record Job(UUID id, UUID source, Snapshot snapshot, Phase phase, long version, int position,
			String ticket, String error) {
		Status view() {
			var approved = snapshot.consent();
			return new Status(id, phase, version, position, ticket, error, approved.model().name(), snapshot.chosen(),
					approved.usdMillis(), approved.revision());
		}

		void verify(long requested, String approval, int price, boolean confirmed) {
			var consent = snapshot.consent();
			if (!confirmed || requested != version || !consent.revision().equals(approval)
					|| price != consent.usdMillis()) throw conflict();
		}
	}

	private final JdbcClient db;
	private final ObjectMapper json;
	private final StudioRepository projects;
	private final StudioFiles files;

	ExternalVideoJobs(JdbcClient db, ObjectMapper json, StudioRepository projects, StudioFiles files) {
		this.db = db;
		this.json = json;
		this.projects = projects;
		this.files = files;
	}

	private ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }

	private Job latest(UUID source, long owner) {
		return db.sql("""
				SELECT v.*, TIMESTAMPDIFF(SECOND, v.touched_at, CURRENT_TIMESTAMP(6)) > 240 AS stale
				FROM studio_external_video v JOIN flow f ON v.source_id = f.id
				WHERE v.source_id = ? AND f.user_id = ? AND f.deleted_at IS NULL
				ORDER BY v.sequence_id DESC LIMIT 1
				""").params(source.toString(), owner).query((rs, row) -> {
					var phase = Phase.valueOf(rs.getString("phase"));
					if (rs.getBoolean("stale")) phase = phase.afterInterruption();
					return new Job(UUID.fromString(rs.getString("id")), source,
							json.readValue(rs.getString("snapshot"), Snapshot.class), phase,
							rs.getLong("revision"), rs.getInt("position_idx"), rs.getString("ticket"), rs.getString("error_code"));
				}).optional().orElse(null);
	}

	Job load(UUID source, UUID id, long owner) {
		var job = latest(source, owner);
		if (job == null || !id.equals(job.id())) throw missing();
		return job;
	}

	Menu menu(UUID source, long owner) {
		var original = projects.find(source, owner).orElseThrow(this::missing);
		var previous = latest(source, owner);
		return new Menu(quote(original, files, previous == null ? null : previous.id()),
				previous == null ? null : previous.view());
	}

	@Transactional
	Status create(UUID source, long owner, Consent consent) {
		// Serialize approvals per source. Include the last job in the quote so double clicks,
		// stale tabs and retries with a new UUID cannot reserve a second batch.
		var locked = db.sql("""
				SELECT f.id FROM flow f JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.id = ? AND f.user_id = ? AND f.deleted_at IS NULL FOR UPDATE
				""").params(source.toString(), owner).query(String.class).optional();
		if (locked.isEmpty()) throw missing();
		var original = projects.find(source, owner).orElseThrow(this::missing);
		var previous = latest(source, owner);
		if (previous != null) {
			if (previous.snapshot().consent().equals(consent)) return previous.view();
			if (previous.phase().active() || previous.snapshot().consent().requestId().equals(consent.requestId()))
				throw conflict();
		}
		var approval = approve(original, consent, quote(original, files, previous == null ? null : previous.id()));
		var id = UUID.randomUUID();
		try { files.copyStoryboard(original, id); }
		catch (IOException ex) { throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT); }
		db.sql("""
				INSERT INTO studio_external_video (id, source_id, request_id, snapshot, phase)
				VALUES (?, ?, ?, ?, 'READY')
				""").params(id.toString(), source.toString(), consent.requestId().toString(), json.writeValueAsString(approval)).update();
		return new Job(id, source, approval, Phase.READY, 0, 0, null, null).view();
	}

	// Each state change has a single winner. In particular, commit SUBMITTING before
	// handing any data to fal, with no database lock held over the network call.
	Job move(Job job, long owner, Phase phase, int position, String ticket, String error) {
		int count = db.sql("""
				UPDATE studio_external_video v JOIN flow f ON f.id = v.source_id
				SET v.phase = :phase, v.position_idx = :position, v.ticket = :ticket, v.error_code = :error,
					v.revision = v.revision + 1, v.touched_at = CURRENT_TIMESTAMP(6)
				WHERE v.id = :id AND f.user_id = :owner AND f.deleted_at IS NULL AND v.revision = :revision
				""").param("phase", phase.name()).param("position", position).param("ticket", ticket)
				.param("error", error).param("id", job.id().toString()).param("owner", owner)
				.param("revision", job.version()).update();
		if (count != 1) throw conflict();
		return new Job(job.id(), job.source(), job.snapshot(), phase, job.version() + 1, position, ticket, error);
	}

	@Transactional(rollbackFor = IOException.class)
	void publish(Job job, long owner, Path ready, Path target) throws IOException {
		var snapshot = job.snapshot();
		var tier = snapshot.consent().model();
		String displayName = snapshot.script().title();
		String suffix = " · " + tier.label + (job.position() < snapshot.chosen().size() ? " 일부" : "");
		int limit = 100 - suffix.length();
		if (displayName.length() > limit)
			displayName = displayName.substring(0, Character.isHighSurrogate(displayName.charAt(limit - 1)) ? limit - 1 : limit);
		int inserted = db.sql("""
				INSERT INTO flow (id, user_id, created_at, display_name, prompt, ideas)
				SELECT ?, user_id, CURRENT_TIMESTAMP(6), ?, ?, ideas FROM flow
				WHERE id = ? AND user_id = ? AND deleted_at IS NULL
				""").params(job.id().toString(), displayName + suffix, snapshot.prompt(), job.source().toString(), owner).update();
		if (inserted != 1) throw missing();
		db.sql("""
				INSERT INTO flow_studio(flow_id, status, selection, script, assets, audio_upload, script_provider, changed_at)
				VALUES (:id, 'COMPLETE', :selection, :script, JSON_ARRAY(), :audio, 'local', CURRENT_TIMESTAMP(6))
				""").param("id", job.id().toString()).param("selection", json.writeValueAsString(snapshot.selection()))
				.param("script", json.writeValueAsString(snapshot.script())).param("audio", snapshot.audioUpload()).update();
		move(job, owner, Phase.COMPLETE, job.position(), null, null);
		Files.move(ready, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}
}
