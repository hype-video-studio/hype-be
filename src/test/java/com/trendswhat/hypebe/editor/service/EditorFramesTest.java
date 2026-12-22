package com.trendswhat.hypebe.editor.service;

import java.awt.Color;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class EditorFramesTest {
	@TempDir Path dir;

	@Test
	void replacingTheSourceInvalidatesTheStripWithoutCollidingWithSingleFrames() throws Exception {
		var video = Files.writeString(dir.resolve("source.mp4"), "first");
		var strip = EditorFrames.filmstripPath(video);
		assertNotEquals(EditorFrames.framePath(video, 0), strip);
		assertEquals(strip, EditorFrames.filmstripPath(video));
		Files.writeString(video, "replacement");
		assertNotEquals(strip, EditorFrames.filmstripPath(video));
	}

	@Test
	void aSingleCachedJpegTracksSecondsInSourceOrder() throws Exception {
		assumeTrue(Arrays.stream(System.getenv("PATH").split(File.pathSeparator))
				.anyMatch(folder -> Files.isExecutable(Path.of(folder, "ffmpeg"))));
		var video = dir.resolve("source.mp4");
		MediaProcess.run(dir, List.of("ffmpeg", "-v", "error", "-nostdin", "-f", "lavfi",
				"-i", "color=red:s=144x256:r=2:d=15", "-f", "lavfi", "-i", "color=blue:s=144x256:r=2:d=15",
				"-filter_complex", "[0:v][1:v]concat=n=2:v=1:a=0", "-threads", "1", "source.mp4"), 15);
		var strip = EditorFrames.filmstripPath(video);
		EditorFrames.filmstrip(video, strip);
		var image = ImageIO.read(strip.toFile());
		assertEquals(112 * Studio.TOTAL_SECONDS, image.getWidth());
		assertEquals(96, image.getHeight());
		assertTrue(new Color(image.getRGB(14 * 112 + 56, 48)).getRed() > 220);
		assertTrue(new Color(image.getRGB(15 * 112 + 56, 48)).getBlue() > 220);
		var generated = Files.getLastModifiedTime(strip);
		EditorFrames.filmstrip(video, strip);
		assertEquals(generated, Files.getLastModifiedTime(strip));
	}
}
