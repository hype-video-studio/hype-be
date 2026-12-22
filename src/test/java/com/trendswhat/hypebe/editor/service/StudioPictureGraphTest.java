package com.trendswhat.hypebe.editor.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioPictureGraphTest {
	private static StudioTimeline.Clip cut(int start, int end, int in, int out) {
		return new StudioTimeline.Clip(UUID.randomUUID(), 0, start, end, in, out);
	}

	@Test void mergesOnlyUnchangedContiguousCutsAndSeeksToTheLastWholeSecond() {
		var ranges = StudioPictureGraph.ranges(List.of(cut(527, 720, 12, 3), cut(0, 300, 0, 0), cut(300, 527, 0, 0)));
		assertEquals(2, ranges.size());
		assertEquals(21, ranges.getFirst().seek());
		assertEquals("trim=start_frame=23:end_frame=216,setpts=N/(24*TB),fade=t=in:s=0:n=12,fade=t=out:s=189:n=3",
				ranges.getFirst().filter());
		assertEquals(new StudioPictureGraph.Range(0, 527, 0, 0), ranges.getLast());
	}

	@Test void boundsTheDecoderCountAndPreservesTheExactBatchDuration() {
		var batch = List.of(new StudioPictureGraph.Range(519, 720, 12, 0),
				new StudioPictureGraph.Range(1, 2, 0, 0));
		var command = StudioPictureGraph.partial(Path.of("movie.mp4"), batch, "part-0.mp4");
		assertEquals("202", command.get(command.indexOf("-frames:v") + 1));
		assertTrue(command.contains("-an"));
		assertThrows(IllegalArgumentException.class, () -> StudioPictureGraph.partial(Path.of("movie.mp4"),
				java.util.Collections.nCopies(StudioPictureGraph.MAX_INPUT_RANGES + 1, batch.getFirst()), "invalid.mp4"));
	}

	@Test void combinesVideoAndSubtitlesButKeepsTheRecordedSoundInputSeparate() {
		var clips = List.of(cut(144, 720, 0, 0), cut(0, 144, 0, 0));
		var asset = new StudioVisual.Asset(UUID.randomUUID(), "sample", StudioVisual.Kind.PHOTO, 720);
		var placement = new StudioVisual.Placement(UUID.randomUUID(), asset.id(), StudioVisual.Layer.OVERLAY, 96, 0, 24);
		var command = StudioPictureGraph.command(Path.of("original.mp4"), StudioPictureGraph.ranges(clips), clips,
				List.of(placement), Map.of(asset.id(), asset), a -> Path.of("photo.jpg"), "drawtext=textfile=subtitle-0.txt", null);
		var graph = command.get(command.indexOf("-filter_complex") + 1);
		assertTrue(graph.contains("[1:v]trim=") && graph.contains("[2:v]trim="));
		assertTrue(graph.contains("[3:v]trim=") && graph.contains("[0:a:0]aresample="));
		assertTrue(graph.contains("gte(n,96)*lt(n,120)"));
		assertTrue(graph.contains("[base1]drawtext=textfile=subtitle-0.txt[picture]"));
		assertEquals(1, command.stream().filter(arg -> arg.equals("libx264")).count());
	}
}
