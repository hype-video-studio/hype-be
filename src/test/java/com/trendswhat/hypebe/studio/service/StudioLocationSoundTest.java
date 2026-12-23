package com.trendswhat.hypebe.studio.service;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioLocationSoundTest {
	@Test void mapsRecordedSoundToTheTrimmedClipsAtTheSameFrameBoundaries() {
		var filter = StudioLocationSound.filter(List.of(
				new StudioTimeline.Clip(UUID.randomUUID(), 1, 241, 720, null, null),
				new StudioTimeline.Clip(UUID.randomUUID(), 0, 0, 241, null, null)));
		assertTrue(filter.contains("[in0]atrim=start_sample=482000:end_sample=1440000"));
		assertTrue(filter.contains("[in1]atrim=start_sample=0:end_sample=482000"));
		assertTrue(filter.endsWith("[part0][part1]concat=n=2:v=0:a=1[sound]"));
	}

	@Test void gapsInTheFootageBecomeSilenceOnlyWhenThereIsARecording() {
		var still = new LocalMovie.Shot(Path.of("photo.jpg"), false, 10);
		var video = new LocalMovie.Shot(Path.of("shot.mp4"), true, 20, null, Path.of("tone.wav"));
		var with = LocalMovie.arguments(List.of(still, video), null);
		var graph = with.get(with.indexOf("-filter_complex") + 1);
		assertTrue(graph.contains("anullsrc=r=48000:cl=stereo,atrim=end_sample=480000"));
		assertTrue(graph.contains("[2:a:0]atrim=end_sample=960000"));
		assertTrue(with.contains("[sound]"));
		assertFalse(with.contains("-an"));
		assertTrue(LocalMovie.arguments(List.of(still, still, still), null).contains("-an"));
	}
}
