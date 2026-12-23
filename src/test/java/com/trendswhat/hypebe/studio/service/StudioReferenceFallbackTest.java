package com.trendswhat.hypebe.studio.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import com.trendswhat.hypebe.studio.domain.ReferenceImageGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StudioReferenceFallbackTest {
	@TempDir Path temp;

	@Test
	void generalScenesUseTheOriginalDraftAndCacheImagesWithoutTourismSearch() throws Exception {
		var flow = UUID.randomUUID();
		var files = new StudioFiles();
		ReflectionTestUtils.setField(files, "root", temp);
		var places = mock(PlacePhotos.class);
		var images = mock(ReferenceImageGenerator.class);
		var scene = new Studio.Cut("시작", "홈카페", "딸기를 썰어요", "Close up", null, null, 0, 10, false);
		var edited = cut("거실", 10, null);
		var original = new Studio.Script("홈카페", null, List.of(scene));
		var script = new Studio.Script("홈카페", null, List.of(scene, edited));
		when(images.available()).thenReturn(true);
		when(images.id()).thenReturn("fixture");
		when(images.generateScene(scene)).thenReturn(StudioPhotoLinksTest.sample(320, 480).readAllBytes());
		var references = new StudioReferences(places, files, new ObjectMapper(), images);
		for (int i = 0; i < 2; i++) {
			var result = references.resolveGeneral(flow, script, original, ignored -> true).orElseThrow();
			assertEquals(Studio.PhotoOrigin.AI, result.cuts().getFirst().photo().origin());
			assertNull(result.cuts().getLast().photo());
		}
		verify(images).generateScene(scene);
		verify(images, never()).generateScene(edited);
		verifyNoInteractions(places);
	}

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
		doReturn("verified-real-photo").when(files).photoFingerprint(flow, real);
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
		doReturn("verified-real-photo").when(files).photoFingerprint(flow, result.cuts().get(1).photo());
		assertEquals(generated, references.resolve(flow, cached, ignored -> true).orElseThrow().cuts().get(2).photo());
		var retitled = new Studio.Cut("수정한 제목", third.place(), third.scene() + " 메모", third.motion(), null, null, 20, 30, false);
		var edited = cached.withCuts(List.of(first, result.cuts().get(1), retitled));
		assertEquals(generated, references.resolve(flow, edited, ignored -> true).orElseThrow().cuts().get(2).photo());
		verify(images, never()).generate(retitled);
		verify(images, times(1)).generate(third);
		verify(images, never()).generate(first);
		verify(images, never()).generate(second);
	}

	@Test
	void sharesAPhotoOnlyForConsecutiveMotionAtTheSamePlaceAndReleasesItAfterReordering() throws Exception {
		var flow = UUID.randomUUID();
		var files = spy(new StudioFiles());
		ReflectionTestUtils.setField(files, "root", temp);
		var places = mock(PlacePhotos.class);
		var images = mock(ReferenceImageGenerator.class);
		var anchor = files.saveLocalPhoto(flow, StudioPhotoLinksTest.sample(300, 400), Studio.PhotoOrigin.UPLOAD, null);
		var another = new Studio.Photo("https://example.org/other.jpg", "https://example.org", "Official", "CC0");
		var first = cut("첨성대", 0, anchor);
		var linked = new Studio.Cut("접근", "첨성대", "가까운 정면", "카메라 전진", null, null, 10, 20, true);
		var separate = cut("첨성대", 20, null);
		when(places.candidates("첨성대")).thenAnswer(call -> Stream.of(another));
		doReturn(true).when(files).savePhoto(flow, another);
		doReturn("other-fingerprint").when(files).photoFingerprint(eq(flow), argThat(p -> another.url().equals(p.url())));

		var references = new StudioReferences(places, files, new ObjectMapper(), images);
		var prepared = references.resolve(flow, new Studio.Script("경주", null, List.of(first, linked, separate)));
		assertEquals(anchor, prepared.cuts().get(1).photo());
		assertEquals(another.url(), prepared.cuts().getLast().photo().url());
		assertTrue(references.complete(flow, prepared));
		var moved = prepared.reorder(List.of(0, 2, 1)).clearDisconnectedPhotoReuse();
		assertNull(moved.cuts().getLast().photo());
	}

	private static Studio.Cut cut(String place, int start, Studio.Photo photo) {
		return new Studio.Cut(place, place, "산책길", "Static framing", null, photo, start, start + 10, false);
	}
}
