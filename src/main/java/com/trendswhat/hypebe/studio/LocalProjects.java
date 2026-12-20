package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.flow.repository.FlowRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Don't hold database connections or locks while decoding video. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalProjects {
	private final FlowRepository flows;
	private final StudioRepository jobs;
	private final StudioFiles files;
	private final StudioVisualRepository visuals;
	private final JdbcClient db;
	private final JsonMapper json;
	private final LocalRenditions renditions;

	LocalProjects(FlowRepository flows, StudioVisualRepository visuals, JdbcClient db, JsonMapper json, StudioRepository jobs,
			StudioFiles files, LocalRenditions renditions) {
		this.renditions = renditions;
		this.files = files;
		this.jobs = jobs;
		this.flows = flows;
		this.visuals = visuals;
		this.db = db;
		this.json = json;
	}

	@Transactional
	void create(UUID id, long owner, Studio.Script script, List<StudioVisual.Asset> media) {
		var selection = new Studio.Selection(Studio.IdeaKind.kind1, script.title(),
				media.isEmpty() ? "경주 여행 샘플" : "내 사진과 영상",
				media.isEmpty() ? Studio.AudioMode.INSTRUMENTAL : Studio.AudioMode.SILENT);
		flows.insert(id, script.title(), owner);
		db.sql("""
				INSERT INTO flow_studio (flow_id, status, selection, script, assets, script_provider, changed_at)
				VALUES (?, 'COMPLETE', ?, ?, JSON_ARRAY(), 'local', CURRENT_TIMESTAMP(6))
				""").params(id.toString(), json.writeValueAsString(selection), json.writeValueAsString(script)).update();
		for (var asset : media) {
			if (!visuals.add(id, owner, asset)) throw new IllegalStateException("Could not add source");
		}
	}

	@Transactional
	UUID copyStoryboard(UUID source, long owner, String name, String revision) {
		var original = source.toString();
		var locked = db.sql("""
				SELECT f.id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
				WHERE f.id = ? AND f.user_id = ? AND f.deleted_at IS NULL FOR UPDATE
				""").params(original, owner).query(String.class).optional();
		if (locked.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var job = renditions.source(jobs.find(source, owner)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
		if (!job.canCopyStoryboard(revision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var id = UUID.randomUUID();
		db.sql("""
				INSERT INTO flow(id, user_id, created_at, display_name, prompt, ideas)
				SELECT ?, user_id, CURRENT_TIMESTAMP(6), ?, prompt, ideas FROM flow WHERE id = ?
				""").params(id.toString(), name, original).update();
		db.sql("""
				INSERT INTO flow_studio(flow_id, status, selection, script, audio_upload, script_provider, changed_at)
				VALUES (?, 'REVIEW', ?, ?, ?, 'local', CURRENT_TIMESTAMP(6))
				""").params(id.toString(), json.writeValueAsString(job.selection().withoutScore()),
						json.writeValueAsString(job.script()), job.audioUpload()).update();
		try {
			files.copyStoryboard(job, id);
		} catch (java.nio.file.NoSuchFileException missing) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (IOException full) {
			throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE);
		}
		return id;
	}

	@Transactional
	void draft(Studio.Job job, long owner, FlowRepository.Flow previous, Studio.Selection selected, Studio.Script script) {
		var locked = flows.lockForGeneration(job.id(), owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var current = jobs.find(job.id(), owner).orElseThrow();
		if (!locked.equals(previous) || current.status() != job.status())
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		boolean pending = script.cuts().stream().anyMatch(c -> c.photo() == null);
		db.sql("""
				INSERT INTO flow_studio (flow_id, status, selection, script, script_provider, error_code, changed_at)
				VALUES (:id, :status, :selection, :script, 'local', :phase, CURRENT_TIMESTAMP(6))
				ON DUPLICATE KEY UPDATE status = :status, selection = :selection, script = :script,
					script_provider = 'local', error_code = :phase, assets = NULL, lease_token = NULL,
					lease_until = NULL, next_run = CURRENT_TIMESTAMP(6)
				""").param("id", job.id().toString()).param("selection", json.writeValueAsString(selected))
				.param("status", pending ? "SCRIPT_PENDING" : "REVIEW").param("phase", pending ? "PHOTO_LOOKUP" : null)
				.param("script", json.writeValueAsString(script)).update();
	}

	@Transactional(rollbackFor = IOException.class)
	void finish(Studio.Job job, long owner, Path staged, Path target) throws IOException {
		if (!jobs.updateRenderState(job, owner, Studio.Status.COMPLETE, job.selection(), job.audioUpload(), List.of()))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}
}
