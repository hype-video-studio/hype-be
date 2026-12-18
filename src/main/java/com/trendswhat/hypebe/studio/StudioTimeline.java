package com.trendswhat.hypebe.studio;

import static com.trendswhat.hypebe.studio.StudioAudio.FRAMES_PER_SECOND;
import static com.trendswhat.hypebe.studio.StudioAudio.TOTAL_FRAMES;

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
import com.trendswhat.hypebe.studio.StudioVisual.Placement;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

final class StudioTimeline {
	static final int MAX_CLIPS = 48;
	static final int MAX_MARKERS = 24;
	static final int MAX_FADE_FRAMES = 48;

	record Clip(@NotNull UUID id, @Min(0) int cutIndex,
			@Min(0) @Max(TOTAL_FRAMES - 1) int sourceInFrame,
			@Min(1) @Max(TOTAL_FRAMES) int sourceOutFrame,
			@Min(0) @Max(MAX_FADE_FRAMES) Integer fadeInFrames, @Min(0) @Max(MAX_FADE_FRAMES) Integer fadeOutFrames) {
		int length() { return sourceOutFrame - sourceInFrame; }
		int fadeIn() { return fadeInFrames == null ? 0 : fadeInFrames; }
		int fadeOut() { return fadeOutFrames == null ? 0 : fadeOutFrames; }
		boolean hasFade() { return fadeIn() != 0 || fadeOut() != 0; }
	}

	record Marker(@Min(0) @Max(TOTAL_FRAMES) int frame, @NotBlank @Size(max = 50) String label) {}

	record Caption(@Min(0) @Max(TOTAL_FRAMES - 1) int startFrame,
			@Min(1) @Max(TOTAL_FRAMES) int endFrame, @NotBlank @Size(max = 300) String text) {}

	record Arrangement(@Min(0) long revision,
			@NotNull @Size(min = 1, max = MAX_CLIPS) List<@NotNull @Valid Clip> clips,
			@NotNull @Size(max = MAX_MARKERS) List<@NotNull @Valid Marker> markers,
			@Size(max = 80) List<@NotNull @Valid Caption> captions,
			@Size(max = StudioVisual.MAX_PLACEMENTS) List<@NotNull @Valid Placement> visuals,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean captionsEnabled) {
		Arrangement(long revision, List<Clip> clips, List<Marker> markers) {
			this(revision, clips, markers, null, List.of(), null);
		}

		Arrangement {
			if (clips != null) clips = Collections.unmodifiableList(new ArrayList<>(clips));
			if (markers != null) markers = Collections.unmodifiableList(new ArrayList<>(markers));
			if (captions != null) captions = Collections.unmodifiableList(new ArrayList<>(captions));
			visuals = visuals == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(visuals));
			captionsEnabled = Boolean.FALSE.equals(captionsEnabled) ? false : null;
		}
	}

	record SourceCut(String title, String caption, int startFrame, int endFrame, boolean photo) {
		SourceCut(String title, String caption, int startFrame, int endFrame) {
			this(title, caption, startFrame, endFrame, false);
		}
	}

	record View(List<SourceCut> sourceCuts, Arrangement original, Arrangement arrangement) {}
	record SourceSpan(int cutIndex, int startFrame, int endFrame) {}

	static String sourceKey(Studio.Version source) {
		return source.legacy() ? "legacy" : source.id().toString();
	}

	static List<SourceCut> sourceCuts(Studio.Version source) {
		return source.script().cuts().stream().map(cut -> new SourceCut(cut.title(),
				Boolean.FALSE.equals(source.script().titleCaptions()) ? ""
						: cut.lyric() == null || cut.lyric().isBlank() || source.audioUpload() != null ? cut.title() : cut.lyric(),
				cut.startSecond() * FRAMES_PER_SECOND, cut.endSecond() * FRAMES_PER_SECOND, cut.photo() != null)).toList();
	}

	static Arrangement original(List<SourceCut> cuts) {
		var clips = IntStream.range(0, cuts.size()).mapToObj(index -> {
			var cut = cuts.get(index);
			var id = UUID.nameUUIDFromBytes(("studio-cut-" + index).getBytes(StandardCharsets.UTF_8));
			return new Clip(id, index, cut.startFrame(), cut.endFrame(), null, null);
		}).toList();
		return new Arrangement(0, clips, List.of());
	}

	static Arrangement normalize(Arrangement edit, int cutCount) {
		if (!validClips(edit.clips(), cutCount)) throw new IllegalArgumentException("Invalid picture sequence");
		var markers = edit.markers().stream().map(marker -> new Marker(marker.frame(), marker.label().strip()))
				.sorted(Comparator.comparingInt(Marker::frame)).toList();
		if (markers.stream().map(Marker::frame).distinct().count() != markers.size()
				|| markers.stream().anyMatch(marker -> marker.frame() < 0 || marker.frame() > TOTAL_FRAMES
						|| marker.label().isBlank() || marker.label().codePoints().anyMatch(Character::isISOControl))) {
			throw new IllegalArgumentException("Invalid sequence markers");
		}
		return new Arrangement(edit.revision(), edit.clips(), markers, normalizeCaptions(edit.captions()),
				StudioVisual.normalize(edit.visuals()), edit.captionsEnabled());
	}

	private static List<Caption> normalizeCaptions(List<Caption> captions) {
		if (captions == null) return null;
		var ordered = captions.stream().map(cue -> new Caption(cue.startFrame(), cue.endFrame(),
				cue.text().lines().map(String::strip).filter(line -> !line.isEmpty())
						.collect(java.util.stream.Collectors.joining("\n"))))
				.sorted(Comparator.comparingInt(Caption::startFrame)).toList();
		int previousEnd = 0;
		for (var cue : ordered) {
			if (cue.startFrame() < previousEnd || cue.endFrame() <= cue.startFrame() || cue.endFrame() > TOTAL_FRAMES
					|| cue.text().isBlank() || cue.text().codePoints().anyMatch(c -> c != '\n' && c != '\t' && Character.isISOControl(c))) {
				throw new IllegalArgumentException("Invalid caption track");
			}
			previousEnd = cue.endFrame();
		}
		return ordered;
	}

	// The vertical project stays 30 seconds. Split, move and roll each preserve every source frame.
	static boolean validClips(List<Clip> clips, int cutCount) {
		if (clips.isEmpty() || clips.size() > MAX_CLIPS || clips.stream().map(Clip::id).distinct().count() != clips.size()) return false;
		int end = 0;
		for (var clip : clips.stream().sorted(Comparator.comparingInt(Clip::sourceInFrame)).toList()) {
			if (clip.sourceInFrame() != end || clip.sourceOutFrame() <= end
					|| clip.fadeIn() < 0 || clip.fadeIn() > MAX_FADE_FRAMES
					|| clip.fadeOut() < 0 || clip.fadeOut() > MAX_FADE_FRAMES
					|| clip.fadeIn() + clip.fadeOut() >= clip.length()
					|| clip.cutIndex() < 0 || clip.cutIndex() >= cutCount) return false;
			end = clip.sourceOutFrame();
		}
		return end == TOTAL_FRAMES;
	}

	static List<SourceSpan> sourceSpans(List<Clip> clips, List<SourceCut> cuts) {
		var spans = new ArrayList<SourceSpan>();
		int outputStart = 0;
		for (var clip : clips) {
			for (int index = 0; index < cuts.size(); index++) {
				var source = cuts.get(index);
				int first = Math.max(clip.sourceInFrame(), source.startFrame());
				int end = Math.min(clip.sourceOutFrame(), source.endFrame());
				if (first >= end) continue;
				int start = outputStart + first - clip.sourceInFrame();
				spans.add(new SourceSpan(index, start, start + end - first));
			}
			outputStart += clip.length();
		}
		return spans;
	}

	static List<Caption> captionCues(Arrangement arrangement, List<SourceCut> cuts) {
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

	static String captions(List<Clip> clips, List<SourceCut> cuts) {
		return captions(automaticCaptions(clips, cuts));
	}

	static String captions(List<Caption> cues) {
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
		return String.format(Locale.ROOT, "00:00:%02d.%03d", millis / 1000, millis % 1000);
	}

	static boolean needsRender(List<Clip> clips) {
		return !isSourceOrder(clips) || clips.stream().anyMatch(Clip::hasFade);
	}

	static boolean needsRender(Arrangement arrangement) {
		return needsRender(arrangement.clips()) || !arrangement.visuals().isEmpty();
	}

	static boolean isSourceOrder(List<Clip> clips) {
		int end = 0;
		for (var clip : clips) {
			if (clip.sourceInFrame() != end) return false;
			end = clip.sourceOutFrame();
		}
		return end == TOTAL_FRAMES;
	}
}
