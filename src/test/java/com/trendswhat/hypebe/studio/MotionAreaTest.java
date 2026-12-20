package com.trendswhat.hypebe.studio;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.WanVideoModel.Profile;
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
			new WanVideoJobs.Selection(id, "rev", Profile.STAGED, List.of(1), "wind", true, null, false, top).verify(original);
		}
		new WanVideoJobs.Selection(id, "rev", Profile.STAGED_HD, List.of(1), "wind", true, null, true, null).verify(original);
		new WanVideoJobs.Selection(id, "rev", Profile.STAGED_HD_45, List.of(1), "wind", true, null, true, null).verify(original);
		var areas = List.of(
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED_HD_45, List.of(1), "wind", true, null, false, 654),
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED_HD, List.of(1), "wind", true, null, false, 654),
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED, List.of(0, 1), "wind", true, null, false, 0),
				new WanVideoJobs.Selection(id, "rev", Profile.COMPACT, List.of(1), "wind", true, null, false, 0),
				new WanVideoJobs.Selection(id, "rev", Profile.CINEMA, List.of(0), "wind", false, null, false, 0),
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, true, 0),
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, false, -2),
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, false, 1310),
				new WanVideoJobs.Selection(id, "rev", Profile.STAGED, List.of(0), "wind", true, null, false, 301));
		for (var request : areas) assertThrows(ResponseStatusException.class, () -> request.verify(original));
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
