package com.trendswhat.hypebe.editor.domain;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.editor.domain.StudioVisual.Placement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class StudioTimeline {
	private StudioTimeline() {}

	public static final int TOTAL_SECONDS = 30;
	public static final int FRAMES_PER_SECOND = 24;
	public static final int TOTAL_FRAMES = TOTAL_SECONDS * FRAMES_PER_SECOND;
	public static final int MAX_CLIPS = 48;
	public static final int MAX_MARKERS = 24;
	public static final int MAX_FADE_FRAMES = 48;
	public static final int MAX_EDIT_FRAMES = TOTAL_FRAMES * 4;

	public enum Canvas { PORTRAIT, LANDSCAPE, SQUARE }
	public enum Mosaic { FULL, FACES, TOP, CENTER, BOTTOM, LEFT, RIGHT }
	public enum Position { TOP, CENTER, BOTTOM }
	public enum Typeface { SANS, SERIF, BOLD }

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Look(@Min(-80) @Max(80) Integer brightness, @Min(30) @Max(200) Integer contrast,
			@Min(0) @Max(200) Integer saturation, @Min(-100) @Max(100) Integer warmth,
			Boolean stabilize, Mosaic mosaic) {}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record CaptionStyle(@jakarta.validation.constraints.Pattern(regexp = "#[0-9A-Fa-f]{6}") String color,
			@Min(16) @Max(72) Integer size, Position position, Typeface font, Boolean box) {}

	public record Clip(@NotNull UUID id, @Min(0) int cutIndex,
			@Min(0) @Max(TOTAL_FRAMES - 1) int sourceInFrame,
			@Min(1) @Max(TOTAL_FRAMES) int sourceOutFrame,
			@Min(0) @Max(MAX_FADE_FRAMES) Integer fadeInFrames, @Min(0) @Max(MAX_FADE_FRAMES) Integer fadeOutFrames,
			@JsonInclude(JsonInclude.Include.NON_NULL) @Min(1) @Max(MAX_EDIT_FRAMES) Integer playFrames,
			@JsonInclude(JsonInclude.Include.NON_NULL) @Valid Look look) {
		public Clip(UUID id, int cutIndex, int sourceInFrame, int sourceOutFrame, Integer fadeInFrames, Integer fadeOutFrames) {
			this(id, cutIndex, sourceInFrame, sourceOutFrame, fadeInFrames, fadeOutFrames, null, null);
		}
		public int sourceLength() { return sourceOutFrame - sourceInFrame; }
		public int length() { return playFrames == null ? sourceLength() : playFrames; }
		public int offset(int sourceFrame) {
			return (int) Math.round((sourceFrame - sourceInFrame) * (double) length() / sourceLength());
		}
		public int fadeIn() { return fadeInFrames == null ? 0 : fadeInFrames; }
		public int fadeOut() { return fadeOutFrames == null ? 0 : fadeOutFrames; }
		public boolean hasFade() { return fadeIn() != 0 || fadeOut() != 0; }
	}

	public record Marker(@Min(0) @Max(MAX_EDIT_FRAMES) int frame, @NotBlank @Size(max = 50) String label) {}

	public record Caption(@Min(0) @Max(MAX_EDIT_FRAMES - 1) int startFrame,
			@Min(1) @Max(MAX_EDIT_FRAMES) int endFrame, @NotBlank @Size(max = 300) String text,
			@JsonInclude(JsonInclude.Include.NON_NULL) @Valid CaptionStyle style) {
		public Caption(int startFrame, int endFrame, String text) { this(startFrame, endFrame, text, null); }
	}

	public record Arrangement(@Min(0) long revision,
			@NotNull @Size(min = 1, max = MAX_CLIPS) List<@NotNull @Valid Clip> clips,
			@NotNull @Size(max = MAX_MARKERS) List<@NotNull @Valid Marker> markers,
			@Size(max = 80) List<@NotNull @Valid Caption> captions,
			@Size(max = StudioVisual.MAX_PLACEMENTS) List<@NotNull @Valid Placement> visuals,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean captionsEnabled,
			@JsonInclude(JsonInclude.Include.NON_NULL) @Min(1) @Max(MAX_EDIT_FRAMES) Integer durationFrames,
			@JsonInclude(JsonInclude.Include.NON_NULL) Canvas canvas) {
		public Arrangement(long revision, List<Clip> clips, List<Marker> markers, List<Caption> captions,
				List<Placement> visuals, Boolean captionsEnabled) {
			this(revision, clips, markers, captions, visuals, captionsEnabled, null, null);
		}
		public int frames() { return durationFrames == null ? TOTAL_FRAMES : durationFrames; }
		public Canvas aspect() { return canvas == null ? Canvas.PORTRAIT : canvas; }
		public Arrangement withRevision(long next) {
			return new Arrangement(next, clips, markers, captions, visuals, captionsEnabled, durationFrames, canvas);
		}
		public Arrangement(long revision, List<Clip> clips, List<Marker> markers) {
			this(revision, clips, markers, null, List.of(), null);
		}

		public Arrangement {
			if (clips != null) clips = Collections.unmodifiableList(new ArrayList<>(clips));
			if (markers != null) markers = Collections.unmodifiableList(new ArrayList<>(markers));
			if (captions != null) captions = Collections.unmodifiableList(new ArrayList<>(captions));
			visuals = visuals == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(visuals));
			captionsEnabled = Boolean.FALSE.equals(captionsEnabled) ? false : null;
			if (canvas == Canvas.PORTRAIT) canvas = null;
		}
	}

	public record SourceCut(String title, String caption, int startFrame, int endFrame, boolean photo,
			@JsonInclude(JsonInclude.Include.NON_NULL) Integer scriptIndex,
			@JsonInclude(JsonInclude.Include.NON_NULL) String scene) {
		public SourceCut(String title, String caption, int startFrame, int endFrame, boolean photo) {
			this(title, caption, startFrame, endFrame, photo, null, null);
		}

		public SourceCut(String title, String caption, int startFrame, int endFrame) {
			this(title, caption, startFrame, endFrame, false);
		}
	}

	public record SourceSpan(int cutIndex, int startFrame, int endFrame) {}

	public static Arrangement original(List<SourceCut> cuts) {
		var clips = IntStream.range(0, cuts.size()).mapToObj(index -> {
			var cut = cuts.get(index);
			var key = cut.scriptIndex() == null ? "studio-cut-" + index : "studio-shot-" + cut.startFrame();
			var id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
			return new Clip(id, index, cut.startFrame(), cut.endFrame(), null, null);
		}).toList();
		return new Arrangement(0, clips, List.of());
	}

	public static Arrangement normalize(Arrangement edit, int cutCount) {
		if (!validClips(edit.clips(), cutCount, edit.durationFrames())) throw new IllegalArgumentException("Invalid picture sequence");
		var markers = edit.markers().stream().map(marker -> new Marker(marker.frame(), marker.label().strip()))
				.sorted(Comparator.comparingInt(Marker::frame)).toList();
		if (markers.stream().map(Marker::frame).distinct().count() != markers.size()
				|| markers.stream().anyMatch(marker -> marker.frame() < 0 || marker.frame() > edit.frames()
						|| marker.label().isBlank() || marker.label().codePoints().anyMatch(Character::isISOControl))) {
			throw new IllegalArgumentException("Invalid sequence markers");
		}
		return new Arrangement(edit.revision(), edit.clips(), markers, normalizeCaptions(edit.captions(), edit.frames()),
				StudioVisual.normalize(edit.visuals(), edit.frames()), edit.captionsEnabled(), edit.durationFrames(), edit.canvas());
	}

	private static List<Caption> normalizeCaptions(List<Caption> captions, int frames) {
		if (captions == null) return null;
		var ordered = captions.stream().map(cue -> new Caption(cue.startFrame(), cue.endFrame(),
				cue.text().lines().map(String::strip).filter(line -> !line.isEmpty())
						.collect(java.util.stream.Collectors.joining("\n")), cue.style()))
				.sorted(Comparator.comparingInt(Caption::startFrame)).toList();
		int previousEnd = 0;
		for (var cue : ordered) {
			if (cue.startFrame() < previousEnd || cue.endFrame() <= cue.startFrame() || cue.endFrame() > frames
					|| cue.text().isBlank() || cue.text().codePoints().anyMatch(c -> c != '\n' && c != '\t' && Character.isISOControl(c))) {
				throw new IllegalArgumentException("Invalid caption track");
			}
			previousEnd = cue.endFrame();
		}
		return ordered;
	}

	// Legacy saves must still partition the full source. A ripple edit declares
	// its exact output frame count and may omit, but never duplicate, source frames.
	public static boolean validClips(List<Clip> clips, int cutCount) {
		return validClips(clips, cutCount, null);
	}

	public static boolean validClips(List<Clip> clips, int cutCount, Integer frames) {
		if (clips.isEmpty() || clips.size() > MAX_CLIPS || clips.stream().map(Clip::id).distinct().count() != clips.size()) return false;
		int end = 0;
		int duration = 0;
		for (var clip : clips.stream().sorted(Comparator.comparingInt(Clip::sourceInFrame)).toList()) {
			if (clip.sourceInFrame() < end || clip.sourceLength() < 1 || clip.sourceOutFrame() > TOTAL_FRAMES
					|| frames == null && (clip.sourceInFrame() != end || clip.length() != clip.sourceLength())
					|| clip.length() < 1 || clip.length() > clip.sourceLength() * 4
					|| clip.sourceLength() > clip.length() * 4 + 2
					|| clip.fadeIn() < 0 || clip.fadeIn() > MAX_FADE_FRAMES
					|| clip.fadeOut() < 0 || clip.fadeOut() > MAX_FADE_FRAMES
					|| clip.fadeIn() + clip.fadeOut() >= clip.length()
					|| clip.cutIndex() < 0 || clip.cutIndex() >= cutCount) return false;
			end = clip.sourceOutFrame();
			duration += clip.length();
		}
		return frames == null ? end == TOTAL_FRAMES : duration == frames && duration <= MAX_EDIT_FRAMES;
	}

	public static List<SourceSpan> sourceSpans(List<Clip> clips, List<SourceCut> cuts) {
		var spans = new ArrayList<SourceSpan>();
		int outputStart = 0;
		for (var clip : clips) {
			for (int index = 0; index < cuts.size(); index++) {
				var source = cuts.get(index);
				int first = Math.max(clip.sourceInFrame(), source.startFrame());
				int end = Math.min(clip.sourceOutFrame(), source.endFrame());
				if (first >= end) continue;
				int start = outputStart + clip.offset(first);
				int stop = outputStart + clip.offset(end);
				if (stop > start) spans.add(new SourceSpan(index, start, stop));
			}
			outputStart += clip.length();
		}
		return spans;
	}

	public static List<Caption> captionCues(Arrangement arrangement, List<SourceCut> cuts) {
		if (Boolean.FALSE.equals(arrangement.captionsEnabled())) return List.of();
		return arrangement.captions() == null ? automaticCaptions(arrangement.clips(), cuts) : arrangement.captions();
	}

	private static List<Caption> automaticCaptions(List<Clip> clips, List<SourceCut> cuts) {
		var cues = new ArrayList<Caption>();
		for (var span : sourceSpans(clips, cuts)) {
			var caption = Objects.toString(cuts.get(span.cutIndex()).caption(), "").strip().replaceAll("\\s+", " ");
			if (caption.isEmpty()) continue;
			var previous = cues.isEmpty() ? null : cues.getLast();
			if (previous != null && previous.endFrame() == span.startFrame() && previous.text().equals(caption)) {
				cues.set(cues.size() - 1, new Caption(previous.startFrame(), span.endFrame(), caption));
			} else {
				cues.add(new Caption(span.startFrame(), span.endFrame(), caption));
			}
		}
		return cues;
	}

	public static String captions(List<Clip> clips, List<SourceCut> cuts) {
		return captions(automaticCaptions(clips, cuts));
	}

	public static String captions(List<Caption> cues) {
		var text = new StringBuilder("WEBVTT\n\n");
		cues.forEach(cue -> appendCue(text, cue.text(), cue.startFrame(), cue.endFrame()));
		return text.toString();
	}

	private static void appendCue(StringBuilder target, String text, int start, int end) {
		if (text.isBlank() || start >= end) return;
		target.append(captionClock(start)).append(" --> ").append(captionClock(end)).append('\n')
				.append(text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("\n\n");
	}

	private static String captionClock(int frame) {
		int millis = (int) Math.round(frame * 1000.0 / FRAMES_PER_SECOND);
		return String.format(Locale.ROOT, "00:%02d:%02d.%03d", millis / 60000, millis / 1000 % 60, millis % 1000);
	}

	public static boolean needsRender(List<Clip> clips) {
		return !isSourceOrder(clips) || clips.stream().anyMatch(c -> c.hasFade() || c.look() != null);
	}

	public static boolean needsRender(Arrangement arrangement) {
		return needsRender(arrangement.clips()) || !arrangement.visuals().isEmpty() || arrangement.canvas() != null;
	}

	public static boolean isSourceOrder(List<Clip> clips) {
		int end = 0;
		for (var clip : clips) {
			if (clip.sourceInFrame() != end || clip.length() != clip.sourceLength()) return false;
			end = clip.sourceOutFrame();
		}
		return end == TOTAL_FRAMES;
	}
}
