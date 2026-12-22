package com.trendswhat.hypebe.editor.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.studio.service.StudioLocationSound;

/** Decode only needed intervals, then place pictures and text before a single H.264 encode. */
public final class StudioPictureGraph {
	// Bound the number of independent source decoders even on 48-cut projects.
	static final int MAX_INPUT_RANGES = 12;

	public record Range(int first, int end, int fadeIn, int fadeOut) {
		int seek() { return first / StudioTimeline.FRAMES_PER_SECOND; }
		boolean fades() { return fadeIn != 0 || fadeOut != 0; }
		String filter() {
			int skipped = seek() * StudioTimeline.FRAMES_PER_SECOND;
			var filter = new StringBuilder("trim=start_frame=").append(first - skipped)
					.append(":end_frame=").append(end - skipped).append(",setpts=N/(24*TB)");
			if (fadeIn > 0) filter.append(",fade=t=in:s=0:n=").append(fadeIn);
			if (fadeOut > 0) filter.append(",fade=t=out:s=").append(end - first - fadeOut - 1).append(":n=").append(fadeOut);
			return filter.toString();
		}
	}

	private StudioPictureGraph() {}

	static List<Range> ranges(List<StudioTimeline.Clip> clips) {
		var result = new ArrayList<Range>();
		for (var clip : clips) {
			var last = result.isEmpty() ? null : result.getLast();
			if (last != null && !last.fades() && !clip.hasFade() && last.end() == clip.sourceInFrame()) {
				result.set(result.size() - 1, new Range(last.first(), clip.sourceOutFrame(), 0, 0));
			} else result.add(new Range(clip.sourceInFrame(), clip.sourceOutFrame(), clip.fadeIn(), clip.fadeOut()));
		}
		return List.copyOf(result);
	}

	private static StringBuilder sequence(Path source, List<Range> ranges, List<String> args) {
		if (ranges.size() > MAX_INPUT_RANGES) throw new IllegalArgumentException("Too many input decoders");
		args.addAll(List.of("ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i", source.toString()));
		var graph = new StringBuilder();
		if (ranges.isEmpty()) {
			graph.append("[0:v]");
		} else {
			var streams = new StringBuilder();
			for (int i = 0; i < ranges.size(); i++) {
				var range = ranges.get(i);
				args.addAll(List.of("-threads", "1", "-ss", Integer.toString(range.seek()), "-i", source.toString()));
				graph.append('[').append(i + 1).append(":v]").append(range.filter()).append("[v").append(i).append("];");
				streams.append("[v").append(i).append(']');
			}
			graph.append(streams).append("concat=n=").append(ranges.size()).append(":v=1:a=0,");
		}
		// concat timestamps are in microseconds. Restore an integral 512 ticks/frame before overlaying.
		graph.append("settb=1/12288,setpts=N*512[base0]");
		return graph;
	}

	static List<String> partial(Path source, List<Range> ranges, String name) {
		return partial(source, ranges, name, EditorResolution.HD);
	}

	public static List<String> partial(Path source, List<Range> ranges, String name, EditorResolution input) {
		var args = new ArrayList<String>();
		var graph = sequence(source, ranges, args);
		args.addAll(List.of("-filter_complex_threads", "1", "-filter_complex", graph.toString(), "-map", "[base0]",
				"-an", "-frames:v", Integer.toString(duration(ranges))));
		if (input == EditorResolution.FHD) fhdBitrate(args);
		addEncoder(args, name);
		return args;
	}

	static int duration(List<Range> ranges) {
		return ranges.stream().mapToInt(range -> range.end() - range.first()).sum();
	}

	static List<String> command(Path source, List<Range> ranges, List<StudioTimeline.Clip> sound,
			List<StudioVisual.Placement> placements, Map<UUID, StudioVisual.Asset> assets,
			Function<StudioVisual.Asset, Path> media, String text, String metadata) {
		return command(source, ranges, sound, placements, assets, media, text, metadata, EditorResolution.HD);
	}

	static List<String> command(Path source, List<Range> ranges, List<StudioTimeline.Clip> sound,
			List<StudioVisual.Placement> placements, Map<UUID, StudioVisual.Asset> assets,
			Function<StudioVisual.Asset, Path> media, String text, String metadata, EditorResolution resolution) {
		return command(source, ranges, sound, placements, assets, media, text, metadata, resolution, EditorResolution.HD);
	}

	public static List<String> command(Path source, List<Range> ranges, List<StudioTimeline.Clip> sound,
			List<StudioVisual.Placement> placements, Map<UUID, StudioVisual.Asset> assets,
			Function<StudioVisual.Asset, Path> media, String text, String metadata, EditorResolution resolution, EditorResolution grid) {
		if (grid.width > resolution.width) throw new IllegalArgumentException("Use the HD preview for HD edits");
		var args = new ArrayList<String>();
		var graph = sequence(source, ranges, args);
		int index = 0;
		for (var clip : placements) {
			var asset = assets.get(clip.assetId());
			if (asset.kind() == StudioVisual.Kind.PHOTO) args.addAll(List.of("-loop", "1", "-framerate", "24"));
			args.addAll(List.of("-threads", "1", "-i", media.apply(asset).toString()));
			boolean full = clip.layer() == StudioVisual.Layer.REPLACEMENT;
			var scale = EditorVisuals.containedScale(full ? grid.width : grid.pixels(clip.bounds().width),
					full ? grid.height : grid.pixels(clip.bounds().height));
			graph.append(";[").append(ranges.size() + index + 1).append(":v]trim=start_frame=").append(clip.sourceInFrame())
					.append(":end_frame=").append(clip.sourceInFrame() + clip.durationFrames()).append(',').append(scale)
					.append(full ? ",format=rgb24,pad=" + grid.width + ":" + grid.height + ":(ow-iw)/2:(oh-ih)/2:black" : ",format=rgba")
					.append(",settb=1/12288,setpts=(N+").append(clip.startFrame()).append(")*512[media").append(index).append(']')
					.append(";[base").append(index).append("][media").append(index).append("]overlay=")
					.append(clip.position(grid)).append(":eof_action=pass:repeatlast=0:enable='gte(n,").append(clip.startFrame())
					.append(")*lt(n,").append(clip.endFrame()).append(")'[base").append(++index).append(']');
		}
		var output = "[base" + index + "]";
		if (resolution == EditorResolution.FHD) fhdBitrate(args);
		if (resolution != grid) {
			// Do this before native text and encode once. Preserve media crops and overlay positions.
			graph.append(';').append(output).append("scale=").append(resolution.width).append(':').append(resolution.height)
					.append(":flags=lanczos+accurate_rnd+full_chroma_int,unsharp=5:5:0.23:5:5:0,setsar=1[scaled]");
			output = "[scaled]";
		}
		if (!text.isEmpty()) {
			graph.append(';').append(output).append(text).append("[picture]");
			output = "[picture]";
		}
		if (!sound.isEmpty()) graph.append(';').append(StudioLocationSound.filter(sound, 0));
		args.addAll(List.of("-filter_complex_threads", "1", "-filter_complex", graph.toString(), "-map", output));
		if (!sound.isEmpty()) args.addAll(List.of("-map", "[sound]", "-c:a", "aac", "-threads:a", "1", "-b:a", "160k"));
		else args.addAll(List.of("-map", "0:a:0?", "-c:a", "copy"));
		args.addAll(List.of("-map_metadata", "0"));
		if (metadata != null) args.addAll(List.of("-metadata", "comment=" + metadata));
		addEncoder(args, "composite.mp4");
		return args;
	}

	private static void fhdBitrate(List<String> args) {
		args.addAll(List.of("-crf", "15", "-maxrate", "26M", "-bufsize", "52M"));
	}

	private static void addEncoder(List<String> args, String name) {
		args.addAll(List.of("-c:v", "libx264", "-threads:v", "3", "-preset", "veryfast", "-bf", "0",
				"-pix_fmt", "yuv420p", "-r", "24", "-video_track_timescale", "12288", "-movflags", "+faststart", name));
	}
}
