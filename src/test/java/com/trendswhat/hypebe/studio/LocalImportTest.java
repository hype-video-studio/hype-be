package com.trendswhat.hypebe.studio;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class LocalImportTest {
	@Test void fileLabelsStayInTheEditorUnlessTheOwnerWantsThemAsCaptions() {
		var cut = new Studio.Cut("IMG_0038", "내 미디어", "IMG_0038.jpg", "줌", null, null, 0, 30, false);
		for (var enabled : new boolean[]{true, false}) {
			var script = new Studio.Script("여행", null, java.util.List.of(cut), null, enabled);
			var version = new Studio.Version(null, true, null, script, java.util.List.of(), null, java.util.List.of());
			var source = StudioTimeline.sourceCuts(version);
			assertEquals("IMG_0038", source.getFirst().title());
			var cues = StudioTimeline.captionCues(StudioTimeline.original(source), source);
			assertEquals(enabled ? 1 : 0, cues.size());
		}
	}

	private LocalProjectController.Input validate(String name, int size) {
		return LocalProjectController.Input.validate(new MockMultipartFile("files", name, null, new byte[size]));
	}

	@Test void acceptsNormalizedImagesAndVideosWithoutTrustingPathOrMime() {
		assertEquals("바다.JPEG", validate("C:\\fakepath\\바다.JPEG", 42).name());
		assertEquals(StudioVisual.Kind.VIDEO, validate("../../강.Mp4", 42).kind());
		assertEquals(StudioVisual.Kind.PHOTO, validate("강.png", 42).kind());
		assertThrows(ResponseStatusException.class, () -> validate("강.mp4.txt", 42));
		assertThrows(ResponseStatusException.class, () -> validate(".mp4", 42));
		assertThrows(ResponseStatusException.class, () -> validate("강.mp4", 0));
		assertThrows(ResponseStatusException.class, () -> validate("아".repeat(137) + ".mp4", 42));
	}
}
