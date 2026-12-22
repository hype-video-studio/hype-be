package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.generation.service.DepthRenderer;
import com.trendswhat.hypebe.studio.domain.PortraitCamera;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LocalMovieTest {
	@Test void usesExplicitMusicAndLeavesNewPhotosSilentOtherwise() {
		var shots = List.of(new LocalMovie.Shot(Path.of("still.jpg"), false, 30));
		var silent = LocalMovie.arguments(shots, null);
		assertTrue(silent.contains("-an"));
		assertEquals(1, silent.stream().filter("-i"::equals).count());

		var audio = Path.of("uploaded.wav");
		var supplied = LocalMovie.arguments(shots, audio);
		assertFalse(supplied.contains("-an"));
		assertEquals(audio.toString(), supplied.get(supplied.lastIndexOf("-i") + 1));
		assertTrue(supplied.contains("1:a:0"));
	}

	@Test void keepsOriginalDepthAudioAndOtherwiseUsesOnlyExplicitMusic(@TempDir Path work) throws IOException {
		var original = work.resolve("original.mp4");
		var audio = work.resolve("uploaded.wav");
		assertEquals(List.of("-an"), DepthRenderer.audioArguments(null, original));
		var supplied = DepthRenderer.audioArguments(audio, original);
		assertEquals(audio.toString(), supplied.get(supplied.indexOf("-i") + 1));
		assertTrue(supplied.contains("1:a:0"));

		Files.createFile(original);
		var preserved = DepthRenderer.audioArguments(audio, original);
		assertEquals(original.toString(), preserved.get(preserved.indexOf("-i") + 1));
		assertTrue(preserved.contains("1:a:0?"));
		assertEquals("copy", preserved.get(preserved.indexOf("-c:a") + 1));
	}

	@Test void movesPhotosContinuouslyWithTheSameFramingAndTiming() {
		var photo = new LocalMovie.Shot(Path.of("original.jpg"), false, 6, "Photo credit");
		var clip = new LocalMovie.Shot(Path.of("recording.mp4"), true, 24);
		var args = LocalMovie.arguments(List.of(photo, clip), null);
		var graph = args.get(args.indexOf("-filter_complex") + 1);
		assertFalse(graph.contains("zoompan"));
		assertTrue(graph.contains("trim=end_frame=1,loop=loop=143:size=1:start=0,perspective=eval=frame:interpolation=cubic"));
		assertTrue(graph.contains("x0=W*0.0169*on/143:y0=H*0.0169*on/143"));
		assertTrue(graph.contains("x3=W-W*0.0169*on/143:y3=H-H*0.0169*on/143,drawtext="));
		assertEquals(graph.indexOf("perspective="), graph.lastIndexOf("perspective="));
		assertTrue(graph.contains("settb=1/24,setpts=N[v0];[1:v]trim=end_frame=576,"));
	}

	@Test void holdsExactlyOnePhotoForTheWholeThirtySecondMovie() {
		var args = LocalMovie.arguments(List.of(new LocalMovie.Shot(Path.of("still.jpg"), false, 30)), null);
		var graph = args.get(args.indexOf("-filter_complex") + 1);
		assertTrue(graph.contains("loop=loop=719:size=1:start=0,"));
		assertTrue(graph.contains("x0=W*0.0169*on/719"));
		assertTrue(graph.contains("settb=1/24,setpts=N[v0];[v0]concat=n=1:v=1:a=0"));
	}

	@Test void normalizesMixedInputsBeforeAssemblyAndTagsBothPortraitSizes() {
		var portrait = new PortraitCamera.View(0, 47, PortraitCamera.Move.STILL);
		var framed = new LocalMovie.Shot(Path.of("still.jpg"), false, 4, null, null, portrait);
		var photo = new LocalMovie.Shot(Path.of("scene.jpg"), false, 22);
		var clip = new LocalMovie.Shot(Path.of("enhanced.mp4"), true, 4);
		var shots = List.of(framed, photo, clip);
		for (var grid : EditorResolution.values()) {
			var mix = LocalMovie.arguments(shots, null, grid);
			var replace = LocalMovie.replaceShots(shots, Path.of("previous.mp4"), grid);
			for (var args : List.of(mix, replace)) {
				for (var flag : List.of("-colorspace", "-color_primaries", "-color_trc"))
					assertEquals("bt709", args.get(args.indexOf(flag) + 1));
				assertEquals("tv", args.get(args.indexOf("-color_range") + 1));
				var graph = args.get(args.indexOf("-filter_complex") + 1);
				assertTrue(graph.contains("out_color_matrix=bt709:out_range=tv"));
				assertTrue(graph.indexOf("out_color_matrix=bt709") < graph.indexOf("overlay="));
				assertTrue(graph.contains("scale=" + grid.width + ":" + grid.height));
			}
		}
	}

	@Test void dividesThirtySecondsWithoutChangingTheClock() {
		for (int count=1;count<=8;count++) {
			var marks=LocalMovie.boundaries(count);
			assertEquals(0,marks.getFirst());
			assertEquals(30,marks.getLast());
			for (int i=0;i<count;i++) assertTrue(marks.get(i+1)>marks.get(i));
		}
		assertThrows(IllegalArgumentException.class,()->LocalMovie.boundaries(0));
		assertThrows(IllegalArgumentException.class,()->LocalMovie.boundaries(9));
		assertThrows(IllegalArgumentException.class,()->LocalMovie.arguments(List.of(new LocalMovie.Shot(Path.of("x"),false,2)),null));
	}

	@Test void replacesOnlyTheChosenFramesOfTheSavedMovie() {
		var original = Path.of("saved.mp4");
		var photo = new LocalMovie.Shot(Path.of("cover.jpg"), false, 6);
		var clip = new LocalMovie.Shot(Path.of("replacement.mp4"), true, 9);
		var args = LocalMovie.replaceShots(List.of(photo, clip, photo, clip), original);
		assertEquals(3, args.stream().filter("-i"::equals).count());
		assertFalse(args.contains("cover.jpg"));
		assertEquals(original.toString(), args.get(args.indexOf("-i") + 1));
		assertTrue(args.contains("0:a:0?"));
		assertEquals("copy", args.get(args.indexOf("-c:a") + 1));
		var filter = args.get(args.indexOf("-filter_complex") + 1);
		assertTrue(filter.contains("setpts=N+144"));
		assertTrue(filter.contains("gte(t,6)*lt(t,15)"));
		assertTrue(filter.contains("setpts=N+504"));
		assertTrue(filter.contains("gte(t,21)*lt(t,30)"));
		assertThrows(IllegalArgumentException.class, () -> LocalMovie.replaceShots(List.of(clip), original));
		assertThrows(IllegalArgumentException.class, () -> LocalMovie.replaceShots(java.util.Collections.nCopies(5, photo), original));
	}
}
