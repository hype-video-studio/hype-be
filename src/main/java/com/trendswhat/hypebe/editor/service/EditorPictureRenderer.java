package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioAssembler;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioLocationSound;
import com.trendswhat.hypebe.studio.service.TravelVideoTitles;

import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.prepareTitleFont;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;
import static com.trendswhat.hypebe.studio.service.MediaProcess.validateEditorClock;
import static com.trendswhat.hypebe.studio.service.MediaProcess.validatePicture;
import static com.trendswhat.hypebe.studio.service.StudioFiles.fingerprint;
import static com.trendswhat.hypebe.studio.service.StudioFiles.localMaster;

public final class EditorPictureRenderer {
	private EditorPictureRenderer() {}

	public static Path render(StudioFiles files, UUID flow, Studio.Version version, StudioTimeline.Arrangement edit, Map<UUID, StudioVisual.Asset> assets,
			List<StudioTimeline.Caption> burn, EditorResolution resolution) throws IOException, InterruptedException {
		var original = files.video(flow, version.mediaId());
		boolean hd = resolution == EditorResolution.HD;
		if (hd && !StudioTimeline.needsRender(edit) && burn.isEmpty()) return original;
		var master = hd ? null : localMaster(original);
		boolean full = master != null && Files.isRegularFile(master, java.nio.file.LinkOption.NOFOLLOW_LINKS);
		if (full && !StudioTimeline.needsRender(edit) && burn.isEmpty()) return master;
		var clean = full ? null : cleanEditorSource(files, flow, version, original);
		var source = full ? master : clean == null ? original : clean;
		var input = full ? EditorResolution.FHD : EditorResolution.HD;
		var ranges = StudioTimeline.needsRender(edit.clips()) ? StudioPictureGraph.ranges(edit.clips()) : List.<StudioPictureGraph.Range>of();
		boolean reorderSound = version.script().hasSourceSound() && !StudioTimeline.isSourceOrder(edit.clips());
		var spans = clean == null ? List.<StudioTimeline.SourceSpan>of()
				: StudioTimeline.sourceSpans(edit.clips(), version.scriptCuts());
		var format = hd ? "composite-v3" : full ? "master-fhd-v2" : "composite-fhd-v2";
		var id = Studio.digest((format + "\n" + fingerprint(source) + "\n" + ranges + "\n" + reorderSound
				+ "\n" + edit.visuals() + "\n" + (clean == null ? "" : version.script()) + "\n" + spans
				+ "\n" + edit.aspect() + "\n" + burn).getBytes(StandardCharsets.UTF_8));
		var output = files.editorPicture(flow, id);
		if (Files.isRegularFile(output)) return output;
		var work = Files.createTempDirectory(output.getParent(), "visual-composite-");
		try {
			source = EditorWorker.redact(work, source, edit.clips());
			if (edit.durationFrames() != null && !StudioTimeline.isSourceOrder(edit.clips())) {
				run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries",
						"stream=index", "-of", "csv=p=0", source.toString()), 10);
				reorderSound = !Files.readString(work.resolve("process.out")).isBlank();
			}
			if (ranges.size() > StudioPictureGraph.MAX_INPUT_RANGES) {
				// Batching bounds memory on a heavily split timeline.
				source = renderManyRanges(files, flow, source, edit.clips(), ranges, reorderSound, input);
				if (input == resolution && clean == null && edit.visuals().isEmpty() && burn.isEmpty()
						&& edit.canvas() == null) return source;
				ranges = List.of();
				reorderSound = false;
			}
			var font = clean != null || !burn.isEmpty() ? prepareTitleFont(work) : null;
			var titles = clean == null ? null
					: TravelVideoTitles.prepare(work, font, version.script(), spans, photo -> files.photo(flow, photo), resolution);
			var text = titles == null ? "" : titles.filters().substring(1);
			if (!burn.isEmpty()) text += (text.isEmpty() ? "" : ",") + TravelVideoTitles.subtitles(work, font, burn, resolution, edit.aspect());
			var args = StudioPictureGraph.command(source, ranges, reorderSound ? edit.clips() : List.of(),
					edit.visuals(), assets, asset -> files.editorVisual(flow, asset), text,
					titles == null ? null : titles.metadata(), resolution, input, edit.aspect());
			run(work, args, hd ? 115 : 170);
			var staged = work.resolve("composite.mp4");
			validatePicture(work, staged, resolution, edit.frames(), edit.aspect());
			validateEditorClock(work, staged, edit.frames());
			Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return output;
		} finally {
			clear(work);
		}
	}

	private static Path cleanEditorSource(StudioFiles files, UUID flow, Studio.Version version, Path original) throws IOException, InterruptedException {
		var id = Studio.digest(("editor-clean-v1\n" + fingerprint(original)).getBytes(StandardCharsets.UTF_8));
		var output = files.editorPicture(flow, id);
		if (Files.isRegularFile(output)) return output;
		var assets = version.assets();
		int seconds = assets.stream().map(Studio.Asset::segment).filter(java.util.Objects::nonNull)
				.mapToInt(Studio.Segment::seconds).sum();
		if (seconds != Studio.TOTAL_SECONDS || assets.stream().anyMatch(asset -> !Files.isRegularFile(files.generatedAsset(flow, asset)))
				|| (version.audioUpload() != null && !Files.isRegularFile(files.audio(flow, version.audioUpload())))) return null;
		StudioAssembler.assemble(files, flow, assets, version.audioUpload(), output, null);
		return output;
	}

	private static Path renderManyRanges(StudioFiles files, UUID flow, Path source, List<StudioTimeline.Clip> clips, List<StudioPictureGraph.Range> ranges,
			boolean sourceSound, EditorResolution input) throws IOException, InterruptedException {
		var kind = sourceSound ? "batch-location-v1" : "batch-v1";
		if (input == EditorResolution.FHD) kind += "-master";
		var id = Studio.digest((kind + "\n" + fingerprint(source) + "\n" + ranges).getBytes(StandardCharsets.UTF_8));
		var output = files.editorPicture(flow, id);
		if (Files.isRegularFile(output)) return output;
		var work = Files.createTempDirectory(output.getParent(), "picture-edit-");
		try {
			var list = new StringBuilder();
			int index = 0;
			for (int offset = 0; offset < ranges.size(); offset += StudioPictureGraph.MAX_INPUT_RANGES) {
				var batch = ranges.subList(offset, Math.min(offset + StudioPictureGraph.MAX_INPUT_RANGES, ranges.size()));
				var part = "part-" + index++ + ".mp4";
				run(work, StudioPictureGraph.partial(source, batch, part, input), input == EditorResolution.HD ? 60 : 120);
				list.append("file '").append(part).append("'\n")
						.append("duration ").append(StudioPictureGraph.duration(batch) / (double) StudioTimeline.FRAMES_PER_SECOND).append('\n');
			}
			Files.writeString(work.resolve("parts.txt"), list);
			var staged = work.resolve("edited.mp4");
			var join = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-f", "concat",
					"-safe", "1", "-i", "parts.txt", "-i", source.toString(), "-map", "0:v:0", "-c:v", "copy"));
			if (sourceSound) {
				join.addAll(List.of("-filter_complex_threads", "1", "-filter_complex", StudioLocationSound.filter(clips),
						"-map", "[sound]", "-c:a", "aac", "-threads:a", "1", "-b:a", "160k"));
			} else {
				join.addAll(List.of("-map", "1:a:0?", "-c:a", "copy"));
			}
			join.addAll(List.of("-map_metadata", "1", "-video_track_timescale", "12288", "-movflags", "+faststart", staged.toString()));
			run(work, join, 30);
			int frames = StudioPictureGraph.duration(ranges);
			validatePicture(work, staged, input, frames, StudioTimeline.Canvas.PORTRAIT);
			validateEditorClock(work, staged, frames);
			Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return output;
		} finally {
			clear(work);
		}
	}
}
