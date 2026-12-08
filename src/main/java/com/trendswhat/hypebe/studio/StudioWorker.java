package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.util.ArrayList;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import static com.trendswhat.hypebe.studio.Studio.AssetStatus.*;
import static com.trendswhat.hypebe.studio.Studio.Status.*;

@Component
@ConditionalOnProperty(name = "studio.worker.enabled", matchIfMissing = true)
class StudioWorker {
	private static final Logger log = LoggerFactory.getLogger(StudioWorker.class);
	private final StudioRepository jobs;
	private final StudioReferences references;
	private final ScriptGenerator writer;
	private final MediaGenerator media;
	private final MusicGenerator music;
	private final StudioFiles files;

	StudioWorker(StudioRepository jobs, StudioReferences references, ScriptGenerator writer, MediaGenerator media, MusicGenerator music, StudioFiles files) {
		this.jobs = jobs;
		this.references = references;
		this.writer = writer;
		this.media = media;
		this.music = music;
		this.files = files;
	}

	@Scheduled(fixedDelay = 1500)
	void process() {
		jobs.claim().ifPresent(job -> {
			if (job.status() == SCRIPT_PENDING) write(job);
			else render(job);
		});
	}

	private void write(Studio.Job job) {
		var script = job.script();
		if (script == null) {
			try {
				script = writeDraft(job);
				if (!jobs.checkpointScript(job, script)) return;
			} catch (RuntimeException ex) {
				log.warn("Script generation failed for flow {} ({})", job.id(), ex.getClass().getSimpleName());
				jobs.finish(job, SCRIPT_FAILED, null, "SCRIPT_FAILED", 0);
				return;
			}
		}
		try {
			jobs.finish(job, REVIEW, references.resolve(job.id(), script), null, 0);
		} catch (RuntimeException ex) {
			log.warn("Photo lookup failed for flow {} ({})", job.id(), ex.getClass().getSimpleName());
			jobs.finish(job, REVIEW, script, "PHOTO_LOOKUP_FAILED", 0);
		}
	}

	private Studio.Script writeDraft(Studio.Job job) {
		var draft = writer.generate(job.prompt(), job.selection());
		if (draft == null || draft.cuts() == null || draft.cuts().size() < Studio.MIN_CUTS || draft.cuts().size() > Studio.MAX_CUTS) {
			throw new IllegalArgumentException("Expected three to eight scenes");
		}
		var cuts = new ArrayList<Studio.Cut>();
		var durations = SegmentPlanner.durations(draft.cuts());
		int start = 0;
		for (var proposed : draft.cuts()) {
			int index = cuts.size();
			int end = start + durations.get(index);
			cuts.add(new Studio.Cut(text(proposed.title(), 60), text(proposed.place(), 100), text(proposed.scene(), 350),
					text(proposed.motion(), 550), job.selection().audioMode() == Studio.AudioMode.VOCAL ? text(proposed.lyric(), 100) : null,
					null, start, end, index > 0 && Boolean.TRUE.equals(proposed.continuePrevious())));
			start = end;
		}
		return new Studio.Script(text(draft.title(), 100),
				job.selection().audioMode() != Studio.AudioMode.SILENT ? text(draft.musicStyle(), 180) : null, cuts);
	}

	private void render(Studio.Job job) {
		var assets = new ArrayList<>(job.assets());
		if (assets.stream().anyMatch(asset -> asset.status() == SUBMITTING)) {
			jobs.finish(job, VIDEO_UNCERTAIN, job.script(), "SUBMISSION_UNCERTAIN", 0);
			return;
		}
		boolean withGeneratedMusic = assets.getLast().segment() == null;
		if (!media.available() || !assets.getFirst().provider().equals(media.id())
				|| (withGeneratedMusic && (!music.available() || !assets.getLast().provider().equals(music.id())))) {
			jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_UNAVAILABLE", 0);
			return;
		}
		if (assets.stream().noneMatch(asset -> asset.status() == SUBMITTED)) {
			for (int index = 0; index < assets.size(); index++) {
				var asset = assets.get(index);
				if (asset.status() != WAITING) continue;
				assets.set(index, asset.withStatus(SUBMITTING, null, null));
				if (!jobs.checkpoint(job, assets)) return;
				String ticket;
				try {
					ticket = asset.segment() != null
							? media.submitSegment(job.id(), asset.segment(), job.script().cuts())
							: music.submit(job.script(), job.selection().audioMode());
				} catch (MediaGenerator.QueueFull ex) {
					assets.set(index, Studio.Asset.waiting(asset.provider(), asset.segment()));
					if (jobs.checkpoint(job, assets)) jobs.finish(job, VIDEO_PENDING, job.script(), "QUEUE_FULL", 60);
					return;
				} catch (MediaGenerator.Rejected ex) {
					assets.set(index, Studio.Asset.waiting(asset.provider(), asset.segment()));
					if (jobs.checkpoint(job, assets)) jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_REJECTED", 0);
					return;
				} catch (RuntimeException ex) {
					log.warn("Unconfirmed media submission for flow {} asset {} ({})", job.id(), index, ex.getClass().getSimpleName());
					jobs.finish(job, VIDEO_UNCERTAIN, job.script(), "SUBMISSION_UNCERTAIN", 0);
					return;
				}
				assets.set(index, asset.withStatus(SUBMITTED, ticket, null));
				if (jobs.checkpoint(job, assets)) jobs.finish(job, VIDEO_PENDING, job.script(), null, 0);
				return;
			}
		}
		try {
			for (int index = 0; index < assets.size(); index++) {
				var asset = assets.get(index);
				if (asset.status() != SUBMITTED) continue;
				String url;
				try {
					url = asset.segment() != null ? media.result(asset.remoteId()) : music.result(asset.remoteId());
				} catch (MediaGenerator.Rejected ex) {
					assets.set(index, Studio.Asset.waiting(asset.provider(), asset.segment()));
					if (jobs.checkpoint(job, assets)) jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_REJECTED", 0);
					return;
				}
				if (url != null) {
					assets.set(index, asset.withStatus(READY, asset.remoteId(), url));
					if (!jobs.checkpoint(job, assets)) return;
				}
			}
			if (assets.stream().anyMatch(asset -> asset.status() != READY)) {
				jobs.finish(job, VIDEO_PENDING, job.script(), null, 6);
				return;
			}
			if (!jobs.checkpoint(job, assets)) return;
			files.assemble(job, assets, media, music);
			jobs.finish(job, COMPLETE, job.script(), null, 0);
		} catch (RestClientResponseException ex) {
			var code = ex.getStatusCode().value();
			if (code == 401 || code == 403 || code == 404 || code == 410) {
				jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_UNAVAILABLE", 0);
			} else {
				jobs.finish(job, VIDEO_PENDING, job.script(), null, 15);
			}
		} catch (RestClientException ex) {
			jobs.finish(job, VIDEO_PENDING, job.script(), null, 15);
		} catch (IOException | RuntimeException ex) {
			log.warn("Video generation failed for flow {} ({})", job.id(), ex.getClass().getSimpleName());
			jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_FAILED", 0);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private static String text(String value, int max) {
		if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing script text");
		var stripped = value.strip();
		if (stripped.length() > max) throw new IllegalArgumentException("Script text too long");
		return stripped;
	}
}
