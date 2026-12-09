package com.trendswhat.hypebe.studio;

import static com.trendswhat.hypebe.studio.StudioAudio.FRAMES_PER_SECOND;
import static com.trendswhat.hypebe.studio.StudioAudio.TOTAL_FRAMES;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

final class StudioTimeline {
	static final int MAX_CLIPS = 48;
	static final int MAX_MARKERS = 24;

	record Clip(@NotNull UUID id, @Min(0) int cutIndex,
			@Min(0) @Max(TOTAL_FRAMES - 1) int sourceInFrame,
			@Min(1) @Max(TOTAL_FRAMES) int sourceOutFrame) {
		int length() { return sourceOutFrame - sourceInFrame; }
	}

	record Marker(@Min(0) @Max(TOTAL_FRAMES) int frame, @NotBlank @Size(max = 50) String label) {}

	record Arrangement(@Min(0) long revision,
			@NotNull @Size(min = 1, max = MAX_CLIPS) List<@NotNull @Valid Clip> clips,
			@NotNull @Size(max = MAX_MARKERS) List<@NotNull @Valid Marker> markers) {
		Arrangement {
			if (clips != null) clips = Collections.unmodifiableList(new ArrayList<>(clips));
			if (markers != null) markers = Collections.unmodifiableList(new ArrayList<>(markers));
		}
	}

	record SourceCut(String title, String caption, int startFrame, int endFrame) {}

	record View(List<SourceCut> sourceCuts, Arrangement original, Arrangement arrangement) {}

	static String sourceKey(Studio.Version source) {
		return source.legacy() ? "legacy" : source.id().toString();
	}

	static List<SourceCut> sourceCuts(Studio.Version source) {
		return source.script().cuts().stream().map(cut -> new SourceCut(cut.title(),
				cut.lyric() == null || source.audioUpload() != null ? cut.scene() : cut.lyric(),
				cut.startSecond() * FRAMES_PER_SECOND, cut.endSecond() * FRAMES_PER_SECOND)).toList();
	}

	static Arrangement original(List<SourceCut> cuts) {
		var clips = IntStream.range(0, cuts.size()).mapToObj(index -> {
			var cut = cuts.get(index);
			var id = UUID.nameUUIDFromBytes(("studio-cut-" + index).getBytes(StandardCharsets.UTF_8));
			return new Clip(id, index, cut.startFrame(), cut.endFrame());
		}).toList();
		return new Arrangement(0, clips, List.of());
	}

	static Arrangement normalize(Arrangement edit, int cutCount) {
		if (!validClips(edit.clips(), cutCount)) throw new IllegalArgumentException("Invalid picture sequence");
		var markers = edit.markers().stream().map(marker -> new Marker(marker.frame(), marker.label().strip()))
				.sorted(Comparator.comparingInt(Marker::frame)).toList();
		if (markers.stream().map(Marker::frame).distinct().count() != markers.size()
				|| markers.stream().anyMatch(marker -> marker.label().isBlank()
						|| marker.label().codePoints().anyMatch(Character::isISOControl))) {
			throw new IllegalArgumentException("Invalid sequence markers");
		}
		return new Arrangement(edit.revision(), edit.clips(), markers);
	}

	// The vertical project stays 30 seconds. Split, move and roll each preserve every source frame.
	static boolean validClips(List<Clip> clips, int cutCount) {
		if (clips.isEmpty() || clips.size() > MAX_CLIPS || clips.stream().map(Clip::id).distinct().count() != clips.size()) return false;
		int end = 0;
		for (var clip : clips.stream().sorted(Comparator.comparingInt(Clip::sourceInFrame)).toList()) {
			if (clip.sourceInFrame() != end || clip.sourceOutFrame() <= end
					|| clip.cutIndex() < 0 || clip.cutIndex() >= cutCount) return false;
			end = clip.sourceOutFrame();
		}
		return end == TOTAL_FRAMES;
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
