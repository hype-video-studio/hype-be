package com.trendswhat.hypebe.studio;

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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

class StudioPhotoLinksTest {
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
		assertEquals(photo.contentHash(), files.photoFingerprint(flow, 0, photo));
		assertEquals(300, ImageIO.read(files.photo(flow, 0, photo).toFile()).getWidth());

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
	void rejectsTextAndTinyImages() throws IOException {
		assertThrows(IOException.class, () -> files.saveLocalPhoto(flow,
				new ByteArrayInputStream("not a photo".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
				Studio.PhotoOrigin.UPLOAD, null));
		assertThrows(IOException.class, () -> files.saveLocalPhoto(flow, sample(100, 100), Studio.PhotoOrigin.UPLOAD, null));
	}

	static ByteArrayInputStream sample(int width, int height) throws IOException {
		var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		var bytes = new ByteArrayOutputStream();
		ImageIO.write(image, "png", bytes);
		return new ByteArrayInputStream(bytes.toByteArray());
	}
}
