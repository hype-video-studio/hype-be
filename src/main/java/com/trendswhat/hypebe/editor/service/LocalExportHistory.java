package com.trendswhat.hypebe.editor.service;

import java.nio.file.Files;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.Page;
import com.trendswhat.hypebe.editor.repository.ExportHistoryRepository;
import com.trendswhat.hypebe.editor.repository.StudioAudioRepository;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.project.service.ProjectCopies;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalExportHistory {
	private static final int PAGE = 8;
	private final ExportHistoryRepository history;
	private final StudioRepository jobs;
	private final StudioFiles files;
	private final ProjectCopies copies;
	private final StudioTimelineRepository timelines;
	private final StudioAudioRepository audio;

	LocalExportHistory(ExportHistoryRepository history, StudioRepository jobs, StudioFiles files, ProjectCopies copies,
			StudioTimelineRepository timelines, StudioAudioRepository audio) {
		this.history = history;
		this.jobs = jobs;
		this.files = files;
		this.copies = copies;
		this.timelines = timelines;
		this.audio = audio;
	}

	String remember(UUID flow, long owner, Studio.Version source, StudioTimeline.Arrangement timeline,
			StudioAudio.Arrangement edit, String video, boolean captions, boolean burned, EditorResolution resolution) throws java.io.IOException {
		var snapshot = new ExportSnapshot(video, source.id(), timeline, edit, captions, captions && burned,
				StudioExportBundle.credits(source.script()), resolution);
		return history.remember(flow, owner, snapshot);
	}

	public Page list(UUID flow, long owner, int page) {
		if (page < 1 || page > 10000) throw DomainException.invalid();
		if (jobs.find(flow, owner).isEmpty()) throw DomainException.missing();
		var rows = history.list(flow, PAGE + 1, (page - 1) * PAGE);
		return new Page(rows.stream().limit(PAGE).toList(), rows.size() > PAGE);
	}

	public ExportSnapshot load(UUID flow, long owner, String id) {
		if (!id.matches("[0-9a-f]{64}")) throw DomainException.missing();
		return history.load(flow, owner, id).orElseThrow(DomainException::missing);
	}

	@Transactional
	public UUID restore(UUID flow, long owner, String id, String name) {
		var snapshot = load(flow, owner, id);
		var job = jobs.find(flow, owner).orElseThrow(DomainException::missing);
		var source = StudioQueries.pictureSource(jobs, job, snapshot.picture());
		if (!Files.isRegularFile(files.video(flow, source.mediaId()))) throw DomainException.missing();
		var copy = copies.create(flow, owner, name);
		if (source.id() != null && !source.id().equals(job.publishedRenderId())
				&& !jobs.publish(jobs.find(copy, owner).orElseThrow(), owner, source.id())) throw DomainException.conflict();
		var key = source.timelineKey();
		var original = StudioTimeline.original(source.sourceCuts());
		var current = timelines.arrangement(copy, key, original);
		var timeline = snapshot.timeline();
		timelines.save(copy, owner, key, original, new StudioTimeline.Arrangement(current.revision(), timeline.clips(),
				timeline.markers(), timeline.captions(), timeline.visuals(), timeline.captionsEnabled()))
				.orElseThrow(DomainException::conflict);
		audio.save(copy, owner, new StudioAudio.Arrangement(audio.arrangement(copy).revision(),
				snapshot.audio().keepOriginal(), snapshot.audio().clips())).orElseThrow(DomainException::conflict);
		return copy;
	}
}
