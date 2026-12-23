package com.trendswhat.hypebe.common.web;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.springframework.http.ContentDisposition;

import static org.junit.jupiter.api.Assertions.*;

class StudioDownloadsTest {
	private final UUID flow = UUID.fromString("12345678-0000-4000-8000-000000000000");
	private final String export = "0123456789abcdef".repeat(4);

	private static Studio.Script script(String title) {
		return new Studio.Script(title, null, List.of());
	}

	private static String filename(String header) {
		var disposition = ContentDisposition.parse(header);
		assertTrue(disposition.isAttachment());
		assertTrue(header.chars().allMatch(c -> c >= 32 && c <= 126));
		return disposition.getFilename();
	}

	@Test
	void pairsTheMovieAndCaptionsAndDistinguishesSeparateEdits() {
		var script = script("경주 여행");
		var video = filename(StudioDownloads.edited(flow, script, export, false));
		var captions = filename(StudioDownloads.edited(flow, script, export, true));
		assertEquals("경주 여행 - 편집본 01234567 - " + flow + ".mp4", video);
		assertEquals(video.replace(".mp4", ".vtt"), captions);
		assertNotEquals(video, filename(StudioDownloads.edited(flow, script, "f".repeat(64), false)));
	}

	@Test
	void namesTheSelectedSourceAndKeepsOlderProjectsDownloadable() {
		var version = UUID.fromString("abcdef12-0000-4000-8000-000000000001");
		var source = new Studio.Version(version, false, null, script("부산의 바다"), List.of(), null, List.of());
		assertEquals("부산의 바다 - 원본 abcdef12 - " + flow + ".mp4", filename(StudioDownloads.original(flow, source)));
		var legacy = new Studio.Version(null, true, null, null, List.of(), null, List.of());
		assertEquals("Hype - 원본 - " + flow + ".mp4", filename(StudioDownloads.original(flow, legacy)));
	}

	@Test
	void removesWindowsSeparatorsAndControlCharactersAndCapsTheFilenameInBytes() {
		var unsafe = script("..\\경주/야경\r\n<>:\"|?*\u202E");
		assertEquals("경주 야경 - 편집본 01234567 - " + flow + ".mp4",
				filename(StudioDownloads.edited(flow, unsafe, export, false)));
		var longName = filename(StudioDownloads.edited(flow, script("🌌".repeat(100)), export, false));
		assertTrue(longName.startsWith("🌌".repeat(40) + " - "));
		assertTrue(longName.getBytes(StandardCharsets.UTF_8).length < 255);
	}
}
