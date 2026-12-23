package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.RenditionRepository;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Publishes an isolated local render as a selectable version of its source project. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalRenditions {
	private final VideoQuota quota;
	private final RenditionRepository versions;
	private final StudioFiles files;
	private final StudioRepository projects;
	private final StudioTimelineRepository timelines;
	private final LocalMusic music;

	LocalRenditions(RenditionRepository versions, StudioFiles files, StudioRepository projects,
			StudioTimelineRepository timelines, LocalMusic music, VideoQuota quota) {
		this.quota = quota;
		this.music = music;
		this.versions = versions;
		this.files = files;
		this.projects = projects;
		this.timelines = timelines;
	}

	public record Original(UUID source, Studio.Selection selection, Studio.Script script, String audioUpload) {
		public Original(Studio.Job job) { this(job.id(), job.selection(), job.script(), job.audioUpload()); }
	}

	// The published snapshot can differ from the last worker attempt or the initial storyboard.
	public Studio.Job source(Studio.Job job) {
		if (job.publishedRenderId() == null) return job;
		var version = published(job);
		return new Studio.Job(job.id(), job.prompt(), job.status(), version.selection(), version.script(), version.assets(),
				job.errorCode(), job.leaseToken(), version.audioUpload(), job.savedScript(), job.savedAssets(),
				job.scriptProvider(), job.savedSelection(), job.renderId(), job.publishedRenderId(), job.replacedSegments());
	}

	private Studio.Version published(Studio.Job job) {
		return projects.findVersion(job.id(), job.publishedRenderId()).orElseThrow(DomainException::conflict);
	}

	public Studio.Job lockedSource(UUID source, long owner) {
		versions.lock(source, owner);
		return source(find(source, owner));
	}

	public Studio.Job eligible(UUID source, long owner) {
		var job = source(find(source, owner));
		if (!job.canGenerateShots()) throw DomainException.conflict();
		return job;
	}

	private Studio.Job find(UUID source, long owner) {
		return projects.find(source, owner).orElseThrow(DomainException::missing);
	}

	@Transactional(rollbackFor = IOException.class)
	public Studio.Job stage(UUID source, long owner, UUID id, String revision) throws IOException {
		versions.lock(source, owner);
		var job = eligible(source, owner);
		if (!job.generationRevision().equals(revision)) throw DomainException.conflict();
		stageFiles(job, id);
		return job;
	}

	// Both approval transactions hold the source lock. Resolve the selected preview
	// under that lock and retain its timeline key with the staged inputs.
	public void stageFiles(Studio.Job job, UUID id) throws IOException {
		Studio.Version base = job.publishedRenderId() == null ? null : published(job);
		var render = base == null ? null : base.mediaId();
		files.stageRendition(job, id, render);
		if (job.status() == Studio.Status.COMPLETE) {
			Files.writeString(files.renditionTimeline(id), base == null ? "legacy" : base.timelineKey());
		}
	}

	public void reserve(long owner, UUID id) { quota.reserve(owner, id, true); }

	public void release(long owner, UUID id) {
		quota.release(owner, id);
	}

	private Path score(UUID id) {
		return files.video(id).resolveSibling("score.mp3");
	}

	// A completed movie already carries its soundtrack. For a first render keep the new local
	// score in the private staging directory so an assembly retry does not regenerate it.
	public Path soundtrack(UUID id, Original original) throws IOException, InterruptedException {
		if (original.audioUpload() != null) return files.audio(id, original.audioUpload());
		if (original.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL
				|| !MusicPresets.supports(original.script().musicStyle()) || Files.isRegularFile(files.originalFootage(id)))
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
	public void publish(UUID id, long owner, Original original, Path ready) throws IOException {
		var flow = original.source();
		versions.lock(flow, owner);
		var current = find(flow, owner);
		if (!source(current).canGenerateShots()) throw DomainException.conflict();

		// First promotion of a completed, unversioned movie keeps its existing path and state.
		var selected = current.publishedRenderId();
		boolean firstMovie = selected == null && current.status() != Studio.Status.COMPLETE;
		// A slow first render must not finalize a storyboard edited in another tab after approval.
		if (firstMovie && !original.equals(new Original(current))) throw DomainException.conflict();
		if (selected == null && !firstMovie) {
			if (!Files.isRegularFile(files.video(flow))) throw new IOException("Missing original");
			selected = UUID.randomUUID();
			versions.insertOriginal(flow, selected, current);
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
		quota.complete(owner, id);
		versions.insertRender(flow, id, selection, original.script(), original.audioUpload());

		var stagedTimeline = files.renditionTimeline(id);
		if (Files.isRegularFile(stagedTimeline)) {
			timelines.snapshot(flow, Files.readString(stagedTimeline), id);
		}

		if (firstMovie) versions.complete(flow, id);
		else if (current.publishedRenderId() == null) versions.publishOriginal(flow, selected);
	}
}
