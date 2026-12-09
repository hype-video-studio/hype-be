package com.trendswhat.hypebe.studio;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StudioReferenceFallbackTest {
	@TempDir Path temp;

	@Test
	void resolvesOfficialPhotoBeforeGeneratingOnlyTheMissingCut() throws Exception {
		var flow = UUID.randomUUID();
		var files = spy(new StudioFiles());
		ReflectionTestUtils.setField(files, "root", temp);
		var places = mock(PlacePhotos.class);
		var images = mock(ReferenceImageGenerator.class);
		var real = new Studio.Photo("https://example.org/real.jpg", "https://example.org", "Official photo", "CC0");
		var handpicked = files.saveLocalPhoto(flow, StudioPhotoLinksTest.sample(300, 400), Studio.PhotoOrigin.UPLOAD, null);
		var first = cut("기존", 0, handpicked);
		var second = cut("공식 사진", 10, null);
		var third = cut("사진 없음", 20, null);
		var script = new Studio.Script("참조 검증", null, List.of(first, second, third));

		when(places.candidates(second.place())).thenReturn(Stream.of(real));
		when(places.candidates(third.place())).thenAnswer(call -> Stream.empty());
		doReturn(true).when(files).savePhoto(flow, real);
		doReturn("verified-real-photo").when(files).photoFingerprint(flow, 1, real);
		when(images.available()).thenReturn(true);
		when(images.id()).thenReturn("fixture-model");
		when(images.generate(third)).thenReturn(StudioPhotoLinksTest.sample(320, 480).readAllBytes());

		var references = new StudioReferences(places, files, new ObjectMapper(), images);
		var frames = new ArrayList<Studio.Script>();
		var result = references.resolve(flow, script, frames::add).orElseThrow();
		assertEquals(2, frames.size());
		assertEquals(handpicked, result.cuts().get(0).photo());
		assertNull(frames.getFirst().cuts().get(2).photo());
		assertEquals(real.url(), result.cuts().get(1).photo().url());
		var generated = result.cuts().get(2).photo();
		assertEquals(Studio.PhotoOrigin.AI, generated.origin());
		assertNull(generated.sourceUrl());

		var cached = new Studio.Script(script.title(), null, List.of(first, result.cuts().get(1), third));
		doReturn("verified-real-photo").when(files).photoFingerprint(flow, 1, result.cuts().get(1).photo());
		assertEquals(generated, references.resolve(flow, cached, ignored -> true).orElseThrow().cuts().get(2).photo());
		verify(images, times(1)).generate(third);
		verify(images, never()).generate(first);
		verify(images, never()).generate(second);
	}

	private static Studio.Cut cut(String place, int start, Studio.Photo photo) {
		return new Studio.Cut(place, place, "산책길", "Static framing", null, photo, start, start + 10, false);
	}
}
