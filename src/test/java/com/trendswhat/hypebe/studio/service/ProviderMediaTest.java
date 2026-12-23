package com.trendswhat.hypebe.studio.service;

import java.util.List;

import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProviderMediaTest {
	private final Studio.Photo archive = new Studio.Photo("https://tong.visitkorea.or.kr/photo.jpg", "", "", "");
	private final Studio.Cut first = new Studio.Cut("다리", "월정교", "남천 너머의 다리", "Slow push towards the bridge",
			"다리를 건너", archive, 0, 10, false);
	private final Studio.Script draft = new Studio.Script("경주 여행", "warm piano", List.of(first));

	@Test
	void retainsVerifiedDraftButConvertsLocalEditsAndLegacyTextToCameraCuesOnly() {
		var verified = ProviderMedia.project(draft, draft, true);
		assertEquals(first.scene(), verified.cuts().getFirst().scene());
		assertEquals(first.motion(), verified.cuts().getFirst().motion());
		assertEquals(first.lyric(), verified.cuts().getFirst().lyric());
		assertEquals(draft.musicStyle(), verified.musicStyle());
		var edit = new Studio.Cut("개인 메모", "월정교", "넓은 전경, 개인 메모", "천천히 줌인, 개인 메모",
				"개인 메모", archive, 0, 10, false);
		var current = new Studio.Script("개인 메모", "warm 개인 메모", List.of(edit));
		for (var projected : List.of(ProviderMedia.project(current, draft, false), ProviderMedia.project(current, null, false))) {
			assertFalse(projected.toString().contains("개인 메모"));
			assertTrue(projected.cuts().getFirst().scene().contains("월정교"));
			assertTrue(projected.cuts().getFirst().scene().contains("넓은 전경"));
			assertTrue(projected.cuts().getFirst().motion().contains("천천히"));
			assertTrue(projected.musicStyle().contains("따뜻한 색감"));
			assertNull(projected.cuts().getFirst().lyric());
		}
		assertThrows(ProviderMedia.Unsupported.class, () -> ProviderMedia.project(current, draft, true));
		assertThrows(ProviderMedia.Unsupported.class, () -> ProviderMedia.project(draft, null, true));
		assertEquals("개인 메모", current.title());
	}

	@Test
	void rejectsUploadsAndUnknownPhotoSourcesBeforeSubmittingServerFundedVideo() {
		ProviderMedia.checkImages(draft);
		ProviderMedia.checkImages(with(Studio.Photo.local(Studio.PhotoOrigin.AI, "generated", "test")));
		for (var blocked : List.of(Studio.Photo.local(Studio.PhotoOrigin.UPLOAD, "mine", "test"),
				new Studio.Photo("https://example.invalid/photo.jpg", "", "", ""),
				new Studio.Photo("http://tong.visitkorea.or.kr/photo.jpg", "", "", ""))) {
			assertThrows(ProviderMedia.Unsupported.class, () -> ProviderMedia.checkImages(with(blocked)));
		}
		assertThrows(ProviderMedia.Unsupported.class, () -> ProviderMedia.checkImages(with(null)));
	}

	@Test
	void imageRequestContainsTheRegisteredLandmarkAndFixedLabelsOnly() {
		var destinations = mock(TravelDestinations.class);
		when(destinations.place("월정교")).thenReturn("월정교");
		var images = new OpenAiReferenceImageGenerator("disabled", "http://127.0.0.1", destinations);
		var cut = new Studio.Cut("개인 메모", "월정교", "개인 메모, 야경", "접사 개인 메모", null, null, 0, 10, false);
		var request = images.request(cut);
		var prompt = (String) request.get("prompt");
		assertTrue(prompt.contains("After nightfall"));
		assertEquals("864x1536", request.get("size"));
		assertEquals("medium", request.get("quality"));
		assertEquals(1, request.get("n"));
		assertTrue(prompt.contains("월정교") && prompt.contains("야경") && prompt.contains("가까운 디테일"));
		assertFalse(prompt.contains("개인 메모"));
		when(destinations.place("월정교")).thenThrow(new TravelDestination.Required());
		assertThrows(TravelDestination.Required.class, () -> images.request(cut));
	}

	@Test
	void refusesDisallowedEditsAndTopicsBeforeLookingUpPhotos() {
		var destinations = mock(TravelDestinations.class);
		var script = new Studio.Script("경주 여행", "파이썬 코드 작성", List.of(first));
		assertThrows(ProviderMedia.Unsupported.class, () -> ProviderMedia.check(destinations, "경주 여행", script));
		verify(destinations).place("월정교");
		doThrow(new TravelDestination.Required()).when(destinations).require("집에서 화분 돌보기");
		assertThrows(TravelDestination.Required.class, () -> ProviderMedia.check(destinations, "집에서 화분 돌보기", draft));
		verify(destinations, times(1)).place(anyString());
	}

	private Studio.Script with(Studio.Photo photo) {
		return draft.withCuts(List.of(first.withPhoto(photo)));
	}
}
