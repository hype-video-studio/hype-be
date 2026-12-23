package com.trendswhat.hypebe.studio.service;

import java.nio.file.Path;
import java.util.List;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.FramingRequest;
import com.trendswhat.hypebe.studio.domain.PortraitCamera.Move;
import com.trendswhat.hypebe.studio.domain.PortraitCamera.View;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PortraitCameraTest {
	private static Studio.Job sample() {
		var job = mock(Studio.Job.class);
		var photo = new Studio.Photo("urn:hype:photo", null, "photo", "private");
		var card = new Studio.Photo("urn:hype:card:sample", null, "card", "private");
		var script = new Studio.Script("우리의 여름", null, List.of(
				new Studio.Cut("해변", "부산", "", "", null, photo, 0, 10, false),
				new Studio.Cut("등대", "부산", "", "", null, photo, 10, 20, false),
				new Studio.Cut("끝", "부산", "", "", null, card, 20, 30, false)));
		when(job.generationRevision()).thenReturn("current");
		when(job.script()).thenReturn(script);
		return job;
	}

	@Test void rejectsMissingUnorderedUnavailableAndStaleFrames() {
		var job = sample();
		var a = new View(0, 0, Move.LEFT);
		var b = new View(1, 100, Move.STILL);
		new FramingRequest("current", List.of(a, b)).verify(job);
		for (var invalid : List.of(new FramingRequest("other", List.of(a)), new FramingRequest("current", null),
				new FramingRequest("current", List.of()), new FramingRequest("current", List.of(b, a)),
				new FramingRequest("current", List.of(a, a)), new FramingRequest("current", List.of(new View(2, 50, Move.PUSH))),
				new FramingRequest("current", List.of(new View(3, 50, Move.PUSH))))) {
			assertThrows(DomainException.class, () -> invalid.verify(job));
		}
	}

	@Test void acceptsOnlyPercentagesAndKnownCameraMotions() {
		for (var bad : List.of(new View(null, 50, Move.LEFT), new View(1, null, Move.LEFT), new View(1, 50, null),
				new View(0, -1, Move.STILL), new View(0, 101, Move.STILL), new View(-1, 0, Move.RIGHT))) {
			assertThrows(IllegalArgumentException.class, () -> LocalMovie.portraitFilter(bad, 24, EditorResolution.FHD));
		}
		for (var move : Move.values()) {
			var crop = LocalMovie.portraitFilter(new View(0, 27, move), 144, EditorResolution.FHD);
			assertTrue(crop.contains("x=(iw-ow)*27/100:y=(ih-oh)*27/100"));
			assertTrue(crop.contains("scale=1080:1920"));
			assertTrue(crop.contains("loop=loop=143"));
			assertEquals(move != Move.STILL, crop.contains("cos(PI*on/143)"));
		}
	}

	@Test void onlyRebuildsPickedPhotosInACompletedMovie() {
		var crop = new View(1, 57, Move.PULL);
		var first = new LocalMovie.Shot(Path.of("preserved.jpg"), false, 10);
		var second = new LocalMovie.Shot(Path.of("framed.jpg"), false, 20, null, null, crop);
		var shots = List.of(first, second);
		var draft = LocalMovie.arguments(shots, null, EditorResolution.FHD);
		var replace = LocalMovie.replaceShots(shots, Path.of("prior.mp4"), EditorResolution.FHD);
		assertTrue(draft.contains("preserved.jpg"));
		assertFalse(replace.contains("preserved.jpg"));
		assertTrue(replace.contains("0:a:0?"));
		var filter = replace.get(replace.indexOf("-filter_complex") + 1);
		assertFalse(filter.contains("gblur"));
		assertTrue(filter.contains("setpts=N+240"));
		assertTrue(filter.contains("gte(t,10)*lt(t,30)"));
		assertThrows(IllegalArgumentException.class, () -> new LocalMovie.Shot(Path.of("movie.mp4"), true, 20, null, null, crop));
	}
}
