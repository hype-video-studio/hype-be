package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.Export;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.ExportRequest;
import com.trendswhat.hypebe.editor.repository.StudioAudioRepository;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.editor.repository.StudioVisualRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.springframework.stereotype.Service;

@Service
public class StudioExportService {
	private final StudioQueries queries;
	private final StudioAudioRepository audio;
	private final StudioTimelineRepository timelines;
	private final StudioVisualRepository visuals;
	private final StudioFiles files;
	private final StudioTranscodeSlots ffmpeg;
	private final Optional<LocalExportHistory> history;

	StudioExportService(StudioQueries queries, StudioAudioRepository audio, StudioTimelineRepository timelines,
			StudioVisualRepository visuals, StudioFiles files, StudioTranscodeSlots ffmpeg, Optional<LocalExportHistory> history) {
		this.queries = queries;
		this.audio = audio;
		this.timelines = timelines;
		this.visuals = visuals;
		this.files = files;
		this.ffmpeg = ffmpeg;
		this.history = history;
	}

	public Export export(UUID id, long owner, ExportRequest request) {
		var job = queries.load(id, owner);
		var edit = audio.arrangement(id);
		if (edit.revision() != request.revision()) throw DomainException.conflict();
		var source = queries.editorSource(job, request.pictureVersion());
		var timeline = request.timelineRevision() == null ? null : exportTimeline(id, source, request.timelineRevision());
		try (var permit = ffmpeg.acquire()) {
			var resolution = EditorResolution.orHD(request.resolution());
			if (timeline == null) {
				var picture = files.video(id, source.mediaId());
				if (resolution == EditorResolution.FHD) {
					var original = StudioTimeline.original(source.sourceCuts());
					picture = EditorPictureRenderer.render(files, id, source, original, Map.of(), List.of(), resolution);
				}
				return new Export(EditorExport.mix(files, id, picture, edit, resolution), false, null, resolution);
			}
			var cues = StudioTimeline.captionCues(timeline, source.sourceCuts());
			boolean burn = !Boolean.FALSE.equals(request.burnCaptions());
			boolean combine = burn && !cues.isEmpty() && (resolution == EditorResolution.FHD || StudioTimeline.needsRender(timeline));
			var sequence = EditorPictureRenderer.render(files, id, source, timeline, visuals.check(id, timeline),
					combine ? cues : List.of(), resolution);
			var mixed = EditorExport.mix(files, id, sequence, edit, resolution, timeline.frames(), timeline.aspect());
			var output = cues.isEmpty() ? mixed : EditorExport.bindCaptions(files, id, mixed, cues, burn && !combine);
			var version = history.isEmpty() ? null : history.get().remember(id, owner, source, timeline, edit,
					output, !cues.isEmpty(), burn, resolution);
			return new Export(output, !cues.isEmpty(), version, resolution);
		} catch (IOException | IllegalArgumentException ex) {
			throw DomainException.processingFailed();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	private StudioTimeline.Arrangement exportTimeline(UUID id, Studio.Version source, long revision) {
		var cuts = source.sourceCuts();
		var timeline = timelines.arrangement(id, source.timelineKey(), StudioTimeline.original(cuts));
		if (timeline.revision() != revision) throw DomainException.conflict();
		if (!StudioTimeline.validClips(timeline.clips(), cuts.size(), timeline.durationFrames())) {
			throw DomainException.processingFailed();
		}
		return timeline;
	}
}
