package com.trendswhat.hypebe.studio.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.service.EditorVisuals;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

public class StudioPhotoLinksTest {
	@TempDir Path temp;
	private final StudioFiles files = new StudioFiles();
	private final UUID flow = UUID.randomUUID();
	private final Clock clock = Clock.fixed(Instant.parse("2026-12-09T00:00:00Z"), ZoneOffset.UTC);

	@BeforeEach
	void useTemporaryStorage() {
		ReflectionTestUtils.setField(files, "root", temp);
	}

	@Test
	void uploadIsNormalizedAndBoundToAnExpiringFlowSpecificLink() throws Exception {
		var photo = files.saveLocalPhoto(flow, sample(300, 480), Studio.PhotoOrigin.UPLOAD, null);
		assertEquals(Studio.PhotoOrigin.UPLOAD, photo.origin());
		assertNull(photo.sourceUrl());
		assertEquals(photo.contentHash(), files.photoFingerprint(flow, photo));
		assertEquals(300, ImageIO.read(files.photo(flow, photo).toFile()).getWidth());

		var origin = "https://api.example.com";
		var links = new StudioPhotoLinks(files, origin, clock);
		var pieces = URI.create(links.url(flow, photo)).getPath().split("/");
		var key = pieces[5];
		var expiry = Long.parseLong(pieces[6]);
		var signature = pieces[7].replace(".jpg", "");
		assertTrue(Files.isRegularFile(links.resolve(flow, key, expiry, signature)));
		assertNull(links.resolve(UUID.randomUUID(), key, expiry, signature));
		assertNull(links.resolve(flow, "../another-file", expiry, signature));
		assertNull(links.resolve(flow, key, expiry - 1, signature));
		assertNull(new StudioPhotoLinks(files, origin, Clock.offset(clock, java.time.Duration.ofHours(4)))
				.resolve(flow, key, expiry, signature));
		assertFalse(new StudioPhotoLinks(files, "", clock).available());
	}

	@Test
	void keepsPortraitDetailForTheMasterAndLimitsOversizedPhotos() throws Exception {
		for (var size : new int[][]{{720, 1280, 720, 1280}, {1080, 1920, 1080, 1920}, {1440, 2560, 1080, 1920}}) {
			var stored = EditorVisuals.prepare(files, flow, "seaside.png", StudioVisual.Kind.PHOTO, sample(size[0], size[1]), null);
			assertEquals(size[2] == 1080 ? EditorResolution.FHD : EditorResolution.HD, stored.grid());
			var picture = ImageIO.read(files.editorVisual(flow, stored.asset()).toFile());
			assertEquals(size[2], picture.getWidth());
			assertEquals(size[3], picture.getHeight());
			assertEquals(StudioTimeline.TOTAL_FRAMES, stored.asset().durationFrames());
		}
	}

	@Test
	void motionWorkerReceivesExactPixelsEvenOnANoisyFrame() throws IOException {
		var original = new BufferedImage(720, 1280, BufferedImage.TYPE_INT_RGB);
		var random = new java.util.Random(185);
		for (int y = 0; y < 1280; y++) {
			for (int x = 0; x < 720; x++) original.setRGB(x, y, random.nextInt());
		}
		var photo = temp.resolve("source.png");
		ImageIO.write(original, "png", photo.toFile());
		var bytes = ReferenceImages.motionInput(photo);
		assertTrue(java.util.Base64.getEncoder().encode(bytes).length + 32_000 < 4_000_000);
		var decoded = ImageIO.read(new ByteArrayInputStream(bytes));
		assertArrayEquals(original.getRGB(0, 0, 720, 1280, null, 0, 720),
				decoded.getRGB(0, 0, 720, 1280, null, 0, 720));
	}

	@Test
	void uploadedFhdReferenceRetainsItsFullHeightForCameraLock() throws IOException {
		var photo = files.saveLocalPhoto(flow, sample(1080, 1920), Studio.PhotoOrigin.UPLOAD, null);
		var saved = files.photo(flow, photo);
		assertTrue(Files.size(saved) <= Studio.MAX_PHOTO_BYTES);
		var decoded = ImageIO.read(saved.toFile());
		assertEquals(1080, decoded.getWidth());
		assertEquals(1920, decoded.getHeight());
	}

	@Test
	void rejectsTextAndTinyImages() throws IOException {
		assertThrows(IOException.class, () -> files.saveLocalPhoto(flow,
				new ByteArrayInputStream("not a photo".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
				Studio.PhotoOrigin.UPLOAD, null));
		assertThrows(IOException.class, () -> files.saveLocalPhoto(flow, sample(100, 100), Studio.PhotoOrigin.UPLOAD, null));
	}

	public static ByteArrayInputStream sample(int width, int height) throws IOException {
		var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		var bytes = new ByteArrayOutputStream();
		ImageIO.write(image, "png", bytes);
		return new ByteArrayInputStream(bytes.toByteArray());
	}
}
