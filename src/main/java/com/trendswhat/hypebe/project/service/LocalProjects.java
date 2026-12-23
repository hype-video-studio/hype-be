package com.trendswhat.hypebe.project.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.repository.StudioVisualRepository;
import com.trendswhat.hypebe.flow.domain.IdeaIdentity;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.project.repository.LocalProjectRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.LocalRenditions;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Don't hold database connections or locks while decoding video. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalProjects {
	private final VideoQuota quota;
	private final FlowRepository flows;
	private final StudioRepository jobs;
	private final StudioFiles files;
	private final StudioVisualRepository visuals;
	private final LocalProjectRepository projects;
	private final LocalRenditions renditions;

	LocalProjects(FlowRepository flows, StudioVisualRepository visuals, LocalProjectRepository projects,
			StudioRepository jobs,
			StudioFiles files, LocalRenditions renditions, VideoQuota quota) {
		this.quota = quota;
		this.renditions = renditions;
		this.files = files;
		this.jobs = jobs;
		this.flows = flows;
		this.visuals = visuals;
		this.projects = projects;
	}

	@Transactional
	public void create(UUID id, long owner, Studio.Script script, List<StudioVisual.Asset> media) {
		var selection = new Studio.Selection(IdeaIdentity.create(), script.title(),
				media.isEmpty() ? "경주 여행 샘플" : "내 사진과 영상",
				media.isEmpty() ? Studio.AudioMode.INSTRUMENTAL : Studio.AudioMode.SILENT);
		flows.insert(id, script.title(), owner);
		projects.insert(id, selection, script);
		for (var asset : media) {
			if (!visuals.add(id, owner, asset)) throw new IllegalStateException("Could not add source");
		}
	}

	@Transactional
	public UUID copyStoryboard(UUID source, long owner, String name, String revision) {
		var job = renditions.lockedSource(source, owner);
		if (!job.canCopyStoryboard(revision)) throw DomainException.conflict();
		var id = UUID.randomUUID();
		projects.copyStoryboard(source, id, name, job);
		try {
			files.copyStoryboard(job, id);
		} catch (java.nio.file.NoSuchFileException missing) {
			throw DomainException.processingFailed();
		} catch (IOException full) {
			throw new DomainException(DomainException.Reason.INSUFFICIENT_RESOURCES);
		}
		return id;
	}

	@Transactional(rollbackFor = IOException.class)
	public void finish(Studio.Job job, long owner, Path staged, Path target, UUID token) throws IOException {
		if (!jobs.updateRenderState(job, owner, Studio.Status.COMPLETE, job.selection(), job.audioUpload(), List.of()))
			throw DomainException.conflict();
		quota.complete(owner, token);
		Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}
}
