package com.trendswhat.hypebe.editor.domain;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StudioAudioPlacementTest {
	private final StudioAudio.Media source = new StudioAudio.Media(UUID.randomUUID(), "Music", 960);

	@Test
	void acceptsAdjacentClipsAndSortsByFrame() {
		var opening = clip(0, 48, 120);
		var ending = clip(120, 360, 600);
		assertEquals(List.of(opening, ending), StudioAudio.sortedPlacements(List.of(ending, opening), List.of(source)));
	}

	@Test
	void rejectsOverlapsAndTrimsPastTheSource() {
		assertThrows(IllegalArgumentException.class, () ->
				StudioAudio.sortedPlacements(List.of(clip(0, 0, 120), clip(119, 9, 6)), List.of(source)));
		assertThrows(IllegalArgumentException.class, () ->
				StudioAudio.sortedPlacements(List.of(clip(719, 960, 1)), List.of(source)));
	}

	@Test
	void permitsOverlapAcrossTracksAndValidatesCombinedFades() {
		var background = clip(0, 0, 120);
		var voice = new StudioAudio.Clip(UUID.randomUUID(), source.id(), 20, 48, 96, 70, false, 1, 24, 12);
		assertEquals(List.of(background, voice), StudioAudio.sortedPlacements(List.of(voice, background), List.of(source)));
		var excessive = new StudioAudio.Clip(UUID.randomUUID(), source.id(), 20, 48, 30, 70, false, 1, 24, 12);
		assertThrows(IllegalArgumentException.class, () ->
				StudioAudio.sortedPlacements(List.of(excessive), List.of(source)));
	}

	private StudioAudio.Clip clip(int at, int in, int length) {
		return new StudioAudio.Clip(UUID.randomUUID(), source.id(), at, in, length, 70, false, null, null, null);
	}
}
