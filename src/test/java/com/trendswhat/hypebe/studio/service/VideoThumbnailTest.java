package com.trendswhat.hypebe.studio.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class VideoThumbnailTest {
	@Test void extractsAndReusesTheRenderedFrame(@TempDir Path work) throws Exception {
		assumeTrue(java.util.Arrays.stream(System.getenv("PATH").split(java.io.File.pathSeparator))
				.anyMatch(dir -> Files.isExecutable(Path.of(dir, "ffmpeg"))));
		MediaProcess.run(work, List.of("ffmpeg", "-v", "error", "-f", "lavfi", "-i",
				"color=blue:s=320x180:r=24", "-t", "1", "video.mp4"), 15);
		var files = new StudioFiles();
		var video = work.resolve("video.mp4");
		var cover = files.videoThumbnail(video);
		var image = ImageIO.read(cover.toFile());
		assertEquals(640, image.getWidth());
		assertEquals(360, image.getHeight());
		assertTrue((image.getRGB(0, 0) & 255) > 240);
		var timestamp = Files.getLastModifiedTime(cover);
		assertEquals(timestamp, Files.getLastModifiedTime(files.videoThumbnail(video)));
	}
}
