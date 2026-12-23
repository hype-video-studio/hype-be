package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.dto.EditorDtos.Preview;
import com.trendswhat.hypebe.editor.dto.EditorDtos.TimelineView;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.editor.repository.StudioVisualRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.springframework.stereotype.Service;

@Service
public class StudioTimelineService {
	private final StudioQueries queries;
	private final StudioTimelineRepository timelines;
	private final StudioVisualRepository visuals;
	private final StudioFiles files;
	private final StudioTranscodeSlots ffmpeg;
	private final Semaphore stills = new Semaphore(1, true);

	public StudioTimelineService(StudioQueries queries, StudioTimelineRepository timelines, StudioVisualRepository visuals,
			StudioFiles files, StudioTranscodeSlots ffmpeg) {
		this.queries = queries;
		this.timelines = timelines;
		this.visuals = visuals;
		this.files = files;
		this.ffmpeg = ffmpeg;
	}

	public TimelineView view(UUID id, UUID version, long owner) {
		var source = sourceForEditor(id, version, owner);
		var cuts = source.sourceCuts();
		var original = original(cuts);
		return new TimelineView(cuts, original, timelines.arrangement(id, source.timelineKey(), original));
	}

	public StudioTimeline.Arrangement save(UUID id, UUID version, long owner, StudioTimeline.Arrangement edit) {
		var source = sourceForEditor(id, version, owner);
		var cuts = source.sourceCuts();
		var original = original(cuts);
		try {
			var normalized = StudioTimeline.normalize(edit, cuts.size());
			visuals.check(id, normalized);
			return timelines.save(id, owner, source.timelineKey(), original, normalized)
					.orElseThrow(DomainException::conflict);
		} catch (IllegalArgumentException invalid) {
			throw DomainException.processingFailed();
		}
	}

	public Preview preview(UUID id, UUID version, long owner, StudioTimeline.Arrangement edit) {
		var source = sourceForEditor(id, version, owner);
		var changes = source.sourceCuts();
		StudioTimeline.Arrangement normalized;
		Map<UUID, StudioVisual.Asset> assets;
		try {
			normalized = StudioTimeline.normalize(edit, changes.size());
			assets = visuals.check(id, normalized);
		} catch (IllegalArgumentException invalid) {
			throw DomainException.processingFailed();
		}
		if (!StudioTimeline.needsRender(normalized)) return new Preview(null);
		try (var permit = ffmpeg.acquire()) {
			var path = EditorPictureRenderer.render(files, id, source, normalized, assets, List.of(), EditorResolution.HD);
			var filename = path.getFileName().toString();
			return new Preview(filename.substring("editor-picture-".length(), filename.length() - ".mp4".length()));
		} catch (IOException ex) {
			throw DomainException.processingFailed();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	public Path previewFile(UUID id, String preview, long owner) {
		if (!preview.matches("[0-9a-f]{64}")) throw DomainException.missing();
		queries.load(id, owner);
		return files.editorPicture(id, preview);
	}

	public List<Integer> sceneChanges(UUID id, UUID version, long owner) {
		var source = sourceForEditor(id, version, owner);
		try (var permit = ffmpeg.acquire()) {
			return EditorFrames.sceneChanges(files.video(id, source.mediaId()));
		} catch (IOException | NumberFormatException error) {
			throw DomainException.processingFailed();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	public Path photo(UUID id, int cut, UUID version, long owner) {
		var source = sourceForEditor(id, version, owner);
		if (cut < 0 || cut >= source.script().cuts().size()) throw DomainException.missing();
		var photo = source.script().cuts().get(cut).photo();
		if (photo == null) throw DomainException.missing();
		return files.photo(id, photo);
	}

	public Path frame(UUID id, Integer frame, UUID version, long owner) {
		if (frame != null && (frame < 0 || frame >= StudioTimeline.TOTAL_FRAMES)) throw DomainException.missing();
		var source = sourceForEditor(id, version, owner);
		var picture = files.video(id, source.mediaId());
		try {
			var still = frame == null ? EditorFrames.filmstripPath(picture) : EditorFrames.framePath(picture, frame);
			if (!Files.isRegularFile(still)) {
				// A previous editor tab can still be finishing a thumbnail when the next one opens.
				if (!stills.tryAcquire(1200, TimeUnit.MILLISECONDS)) throw DomainException.limitReached();
				try {
					if (frame == null) EditorFrames.filmstrip(picture, still);
					else EditorFrames.extract(picture, frame, still);
				} finally {
					stills.release();
				}
			}
			return still;
		} catch (IOException ex) {
			throw DomainException.missing();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	private static StudioTimeline.Arrangement original(List<StudioTimeline.SourceCut> cuts) {
		var original = StudioTimeline.original(cuts);
		if (!StudioTimeline.validClips(original.clips(), cuts.size())) throw DomainException.missing();
		return original;
	}

	private Studio.Version sourceForEditor(UUID id, UUID version, long owner) {
		return queries.editorSource(queries.load(id, owner), version);
	}
}
