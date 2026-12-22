package com.trendswhat.hypebe.editor.domain;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import static com.trendswhat.hypebe.editor.domain.StudioTimeline.FRAMES_PER_SECOND;
import static com.trendswhat.hypebe.editor.domain.StudioTimeline.MAX_EDIT_FRAMES;

public final class StudioAudio {
	private StudioAudio() {}

	public static final int SAMPLE_RATE = 48_000;
	public static final int SAMPLES_PER_FRAME = SAMPLE_RATE / FRAMES_PER_SECOND;
	public static final int MAX_DURATION_SECONDS = 300;
	public static final int MAX_ASSETS = 12;
	public static final int MAX_CLIPS = 12;
	public static final int TRACKS = 2;
	public static final int MAX_UPLOAD_BYTES = 20_000_000;

	public record Media(UUID id, String name, int durationFrames) {}

	public record Clip(@NotNull UUID id, @NotNull UUID mediaId, @Min(0) @Max(MAX_EDIT_FRAMES - 1) int startFrame,
			@Min(0) @Max(MAX_DURATION_SECONDS * FRAMES_PER_SECOND - 1) int sourceInFrame,
			@Min(1) @Max(MAX_EDIT_FRAMES) int durationFrames, @Min(0) @Max(100) int volume, boolean muted,
			@Min(0) @Max(TRACKS - 1) Integer track, @Min(0) @Max(MAX_EDIT_FRAMES) Integer fadeInFrames,
			@Min(0) @Max(MAX_EDIT_FRAMES) Integer fadeOutFrames) {
		public int endFrame() { return startFrame + durationFrames; }
		public int trackIndex() { return track == null ? 0 : track; }
		public int fadeIn() { return fadeInFrames == null ? 0 : fadeInFrames; }
		public int fadeOut() { return fadeOutFrames == null ? 0 : fadeOutFrames; }
	}

	public record Arrangement(@Min(0) long revision, @NotNull Boolean keepOriginal,
			@NotNull @Size(max = MAX_CLIPS) List<@NotNull @Valid Clip> clips) {
		public static Arrangement empty() { return new Arrangement(0, true, List.of()); }
	}

	public static List<Clip> sortedPlacements(List<Clip> clips, List<Media> media) {
		var sources = media.stream().collect(Collectors.toMap(Media::id, Function.identity()));
		var ordered = clips.stream().sorted(Comparator.comparingInt(Clip::startFrame)).toList();
		var ids = new HashSet<UUID>();
		var previousEnd = new int[TRACKS];
		for (var clip : ordered) {
			var source = sources.get(clip.mediaId());
			var track = clip.trackIndex();
			if (source == null || !ids.add(clip.id()) || track < 0 || track >= previousEnd.length
					|| clip.startFrame() < previousEnd[track] || clip.fadeIn() + clip.fadeOut() > clip.durationFrames()
					|| clip.endFrame() > MAX_EDIT_FRAMES || clip.sourceInFrame() + clip.durationFrames() > source.durationFrames()) {
				throw new IllegalArgumentException("Invalid audio placement");
			}
			previousEnd[track] = clip.endFrame();
		}
		return ordered;
	}
}
