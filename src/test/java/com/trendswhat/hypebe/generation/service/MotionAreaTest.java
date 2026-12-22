package com.trendswhat.hypebe.generation.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.MotionArea;
import com.trendswhat.hypebe.generation.domain.WanDevice.Profile;
import com.trendswhat.hypebe.generation.domain.WanVideo;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MotionAreaTest {
	@Test void onlyOneEnhancedWan22ShotCanUseTheSelectedStrip() {
		var original = mock(Studio.Job.class);
		when(original.generationRevision()).thenReturn("rev");
		var photo = new Studio.Photo("urn:hype:photo", null, "photo", "private");
		var cut = new Studio.Cut("A", "a", "s", "m", null, photo, 0, 10, false);
		when(original.script()).thenReturn(new Studio.Script("trip", null, List.of(cut, cut, cut)));
		var id = UUID.randomUUID();
		for (int top : new int[]{0, 654, 1308}) {
			new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(1), "wind", true, null, false, top).verify(original);
			new WanVideo.Selection(id, "rev", Profile.STAGED_FHD_AREA, List.of(1), "wind", true, null, false, top).verify(original);
		}
		new WanVideo.Selection(id, "rev", Profile.STAGED_HD, List.of(1), "wind", true, null, true, null).verify(original);
		new WanVideo.Selection(id, "rev", Profile.STAGED_HD_45, List.of(1), "wind", true, null, true, null).verify(original);
		var areas = List.of(
				new WanVideo.Selection(id, "rev", Profile.STAGED_FHD_AREA, List.of(1), "wind", true, null, false, null),
				new WanVideo.Selection(id, "rev", Profile.STAGED_FHD_AREA, List.of(1, 2), "wind", true, null, false, 124),
				new WanVideo.Selection(id, "rev", Profile.STAGED_FHD_AREA, List.of(1), "wind", false, null, false, 0),
				new WanVideo.Selection(id, "rev", Profile.STAGED_HD_45, List.of(1), "wind", true, null, false, 654),
				new WanVideo.Selection(id, "rev", Profile.STAGED_HD, List.of(1), "wind", true, null, false, 654),
				new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0, 1), "wind", true, null, false, 0),
				new WanVideo.Selection(id, "rev", Profile.COMPACT, List.of(1), "wind", true, null, false, 0),
				new WanVideo.Selection(id, "rev", Profile.CINEMA, List.of(0), "wind", false, null, false, 0),
				new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, true, 0),
				new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, false, -2),
				new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, false, 1310),
				new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, false, 301));
		for (var request : areas) assertThrows(DomainException.class, () -> request.verify(original));
	}

	@Test void fullWidthInputRetainsTheSelectedPixelsAndRealNeighboringRows() throws IOException {
		var image = new BufferedImage(1080, 1920, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < 1920; y++) {
			for (int x : new int[]{0, 8, 570, 1079}) image.setRGB(x, y, (y << 11) | x);
		}
		var stream = new ByteArrayOutputStream();
		ImageIO.write(image, "png", stream);
		for (int top : new int[]{0, 974, 1308}) {
			var patch = ImageIO.read(new ByteArrayInputStream(MotionArea.fullWidth(stream.toByteArray(), top)));
			assertEquals(1088, patch.getWidth());
			assertEquals(704, patch.getHeight());
			for (int x : new int[]{0, 3, 4, 12, 574, 1083, 1084, 1087}) {
				for (int y : new int[]{0, 45, 46, 55, 657, 658, 703}) {
					int line = Math.clamp(top + y - 46, 0, 1919);
					assertEquals(image.getRGB(Math.clamp(x - 4, 0, 1079), line), patch.getRGB(x, y));
				}
			}
		}
		assertThrows(IOException.class, () -> MotionArea.fullWidth(stream.toByteArray(), 1309));
	}

	@Test void fallbackCropsOnlyTheGenerationMarginsBeforePlacingTheStrip() {
		var command = WanVideoJobs.timing(Profile.STAGED_FHD_AREA.frames, 3, 4, 974, true);
		var graph = command.get(command.indexOf("-filter_complex") + 1);
		assertTrue(graph.contains("crop=1080:612:4:46"));
		assertTrue(graph.contains("pad=1080:1920:0:974"));
		assertFalse(graph.contains("scale="));
		assertEquals("72", command.get(command.indexOf("-frames:v") + 1));
		assertThrows(IllegalArgumentException.class, () -> WanVideoJobs.timing(49, 3, 0, null, true));
		assertThrows(IllegalArgumentException.class, () -> WanVideoJobs.timing(65, 3, 0, 0, true));
	}

	@Test void retainedPhotoFadesOnlyAtInternalBoundaries(@TempDir Path dir) throws IOException {
		var image = new BufferedImage(1080, 1920, BufferedImage.TYPE_INT_RGB);
		image.setRGB(1079, 654, 0xa0d0c0);
		var stream = new ByteArrayOutputStream();
		ImageIO.write(image, "png", stream);
		var photo = stream.toByteArray();
		var patch = ImageIO.read(new ByteArrayInputStream(MotionArea.extract(photo, 654)));
		assertEquals(1080, patch.getWidth());
		assertEquals(612, patch.getHeight());
		assertEquals(0xa0d0c0, patch.getRGB(1079, 0) & 0xffffff);
		assertThrows(IOException.class, () -> MotionArea.extract(photo, 1500));
		assertThrows(IOException.class, () -> MotionArea.extract(null, 100));
		for (int top : new int[]{0, 654, 1308}) {
			var target = dir.resolve("cover-" + top + ".png");
			MotionArea.cover(photo, top, target);
			var cover = ImageIO.read(target.toFile());
			assertEquals(0, cover.getRGB(0, top + 300) >>> 24);
			assertEquals(top == 0 ? 0 : 255, cover.getRGB(0, 0) >>> 24);
			assertEquals(top == 1308 ? 0 : 255, cover.getRGB(0, 1919) >>> 24);
			if (top != 0) assertEquals(127, cover.getRGB(5, top + 41) >>> 24);
			if (top != 1308) assertEquals(127, cover.getRGB(5, top + 570) >>> 24);
		}
	}

	@Test void interpolationFallbackRestoresTheFhdCanvas() {
		var args = WanVideoJobs.timing(65, 5, 1, 1046);
		assertEquals("120", args.get(args.indexOf("-frames:v") + 1));
		assertTrue(args.get(args.indexOf("-filter_complex") + 1).contains("pad=1080:1920:0:1046"));
		assertTrue(args.contains("still.png"));
		assertEquals("shot-1.mp4", args.getLast());
	}
}
