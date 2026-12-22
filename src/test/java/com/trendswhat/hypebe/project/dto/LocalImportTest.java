package com.trendswhat.hypebe.project.dto;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.junit.jupiter.api.Assertions.*;

class LocalImportTest {
	@Test void fileLabelsStayInTheEditorUnlessTheOwnerWantsThemAsCaptions() {
		var cut = new Studio.Cut("IMG_0038", "내 미디어", "IMG_0038.jpg", "줌", null, null, 0, 30, false);
		for (var enabled : new boolean[]{true, false}) {
			var script = new Studio.Script("여행", null, java.util.List.of(cut), null, enabled);
			var version = new Studio.Version(null, true, null, script, java.util.List.of(), null, java.util.List.of());
			var source = version.sourceCuts();
			assertEquals("IMG_0038", source.getFirst().title());
			var cues = StudioTimeline.captionCues(StudioTimeline.original(source), source);
			assertEquals(enabled ? 1 : 0, cues.size());
		}
	}

	@Test void usesTheSameGridForLandscapeAndRotatedSources() {
		assertEquals(EditorResolution.FHD, EditorResolution.forInput(1080, 1920));
		assertEquals(EditorResolution.FHD, EditorResolution.forInput(1920, 1080));
		assertEquals(EditorResolution.FHD, EditorResolution.forInput(2160, 3840));
		assertEquals(EditorResolution.FHD, EditorResolution.forInput(1080, 1080));
		assertEquals(EditorResolution.HD, EditorResolution.forInput(720, 1280));
		assertEquals(EditorResolution.HD, EditorResolution.forInput(1280, 720));
		assertEquals(EditorResolution.HD, EditorResolution.forInput(480, 848));
	}

	private LocalProjectDtos.Input validate(String name, int size) {
		return LocalProjectDtos.Input.validate(new MockMultipartFile("files", name, null, new byte[size]));
	}

	@Test void acceptsNormalizedImagesAndVideosWithoutTrustingPathOrMime() {
		assertEquals("바다.JPEG", validate("C:\\fakepath\\바다.JPEG", 42).name());
		assertEquals(StudioVisual.Kind.VIDEO, validate("../../강.Mp4", 42).kind());
		assertEquals(StudioVisual.Kind.PHOTO, validate("강.png", 42).kind());
		assertEquals(DomainException.Reason.UNSUPPORTED_MEDIA, assertThrows(DomainException.class,
				() -> validate("강.mp4.txt", 42)).reason());
		assertThrows(DomainException.class, () -> validate(".mp4", 42));
		assertThrows(DomainException.class, () -> validate("강.mp4", 0));
		assertThrows(DomainException.class, () -> validate("아".repeat(137) + ".mp4", 42));
	}
}
