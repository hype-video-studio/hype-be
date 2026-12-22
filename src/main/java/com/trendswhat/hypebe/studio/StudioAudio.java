package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

final class StudioAudio {
	static final int FRAMES_PER_SECOND = 24;
	static final int SAMPLE_RATE = 48_000;
	static final int SAMPLES_PER_FRAME = SAMPLE_RATE / FRAMES_PER_SECOND;
	static final int TOTAL_FRAMES = Studio.TOTAL_SECONDS * FRAMES_PER_SECOND;
	static final int MAX_DURATION_SECONDS = 300;
	static final int MAX_ASSETS = 12;
	static final int MAX_CLIPS = 12;
	static final int TRACKS = 2;
	static final int MAX_UPLOAD_BYTES = 20_000_000;

	record Media(UUID id, String name, int durationFrames) {}

	record Clip(@NotNull UUID id, @NotNull UUID mediaId, @Min(0) @Max(StudioTimeline.MAX_EDIT_FRAMES - 1) int startFrame,
			@Min(0) @Max(MAX_DURATION_SECONDS * FRAMES_PER_SECOND - 1) int sourceInFrame,
			@Min(1) @Max(StudioTimeline.MAX_EDIT_FRAMES) int durationFrames, @Min(0) @Max(100) int volume, boolean muted,
			@Min(0) @Max(TRACKS - 1) Integer track, @Min(0) @Max(StudioTimeline.MAX_EDIT_FRAMES) Integer fadeInFrames,
			@Min(0) @Max(StudioTimeline.MAX_EDIT_FRAMES) Integer fadeOutFrames) {
		int endFrame() { return startFrame + durationFrames; }
		int trackIndex() { return track == null ? 0 : track; }
		int fadeIn() { return fadeInFrames == null ? 0 : fadeInFrames; }
		int fadeOut() { return fadeOutFrames == null ? 0 : fadeOutFrames; }
	}

	record Arrangement(@Min(0) long revision, @NotNull Boolean keepOriginal,
			@NotNull @Size(max = MAX_CLIPS) List<@NotNull @Valid Clip> clips) {
		static Arrangement empty() { return new Arrangement(0, true, List.of()); }
	}

	record View(Arrangement arrangement, List<Media> media) {}
}
