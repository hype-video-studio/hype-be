package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Job;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Menu;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Phase;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Status;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Consent;
import com.trendswhat.hypebe.generation.dto.ExternalVideoDtos.Step;
import com.trendswhat.hypebe.generation.repository.ExternalVideoRepository;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.LocalRenditions;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.*;

@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class ExternalVideoJobs {
	private final VideoQuota quota;
	private final ExternalVideoRepository jobs;
	private final StudioRepository projects;
	private final StudioFiles files;
	private final LocalRenditions renditions;

	ExternalVideoJobs(ExternalVideoRepository jobs, StudioRepository projects, StudioFiles files, LocalRenditions renditions, VideoQuota quota) {
		this.quota = quota;
		this.renditions = renditions;
		this.jobs = jobs;
		this.projects = projects;
		this.files = files;
	}

	public Job load(UUID source, UUID id, long owner) {
		var job = jobs.latest(source, owner);
		if (job == null || !id.equals(job.id())) throw DomainException.missing();
		return job;
	}

	public Job approved(UUID source, UUID id, long owner, Step step) {
		var job = load(source, id, owner);
		job.verify(step.version(), step.approval(), step.usdMillis(), step.confirmed());
		return job;
	}

	public Menu menu(UUID source, long owner) {
		var original = renditions.source(projects.find(source, owner).orElseThrow(DomainException::missing));
		var previous = jobs.latest(source, owner);
		return new Menu(quote(original, files::photoFingerprint, previous == null ? null : previous.id()),
				previous == null ? null : previous.view());
	}

	@Transactional
	public Status create(UUID source, long owner, Consent consent) {
		// Serialize approvals per source. Include the last job in the quote so double clicks,
		// stale tabs and retries with a new UUID cannot reserve a second batch.
		var original = renditions.lockedSource(source, owner);
		var previous = jobs.latest(source, owner);
		if (previous != null) {
			if (previous.snapshot().consent().equals(consent)) return previous.view();
			if (previous.phase().active() || previous.snapshot().consent().requestId().equals(consent.requestId()))
				throw DomainException.conflict();
		}
		var approval = approve(original, consent, quote(original, files::photoFingerprint, previous == null ? null : previous.id()));
		var id = UUID.randomUUID();
		quota.reserve(owner, id, false);
		try { renditions.stageFiles(original, id); }
		catch (IOException ex) { throw DomainException.processingFailed(); }
		jobs.insert(id, source, approval);
		return new Job(id, source, approval, Phase.READY, 0, 0, null, null).view();
	}

	@Transactional
	public Job move(Job job, long owner, Phase phase, int position, String ticket, String error) {
		var next = jobs.move(job, owner, phase, position, ticket, error);
		if (!phase.active() || error != null) quota.release(owner, job.id());
		else if (phase.locked()) quota.reserve(owner, job.id(), false);
		return next;
	}

	private LocalRenditions.Original original(Job job) {
		var snapshot = job.snapshot();
		return new LocalRenditions.Original(job.source(), snapshot.selection(), snapshot.script(), snapshot.audioUpload());
	}

	public Path soundtrack(Job job) throws IOException, InterruptedException {
		return renditions.soundtrack(job.id(), original(job));
	}

	@Transactional(rollbackFor = IOException.class)
	public void publish(Job job, long owner, Path ready) throws IOException {
		renditions.publish(job.id(), owner, original(job), ready);
		move(job, owner, Phase.COMPLETE, job.position(), null, null);
	}
}
