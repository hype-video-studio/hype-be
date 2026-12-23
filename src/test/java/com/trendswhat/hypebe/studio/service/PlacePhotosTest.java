package com.trendswhat.hypebe.studio.service;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.trendswhat.hypebe.flow.domain.PlaceImages;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.repository.TourismPlaceMapper;
import com.trendswhat.hypebe.flow.repository.TourismPlaceRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PlacePhotosTest {
	private final TourismPlaceMapper db = mock(TourismPlaceMapper.class);
	private final TravelDestinations destinations = mock(TravelDestinations.class);
	private final RestClient.Builder web = RestClient.builder();
	private final MockRestServiceServer remote = MockRestServiceServer.bindTo(web).build();
	private final AtomicInteger failures = new AtomicInteger();
	private static final String NO_TOUR_ITEMS = """
			{"response":{"header":{"resultCode":"0000"},"body":{"totalCount":0,"items":""}}}
			""";
	private static final String NO_WIKI_PAGE = """
			{"batchcomplete":true,"query":{"pages":[{"title":"월정교", "missing":true}]}}
			""";

	@Test
	void prioritizesLocalPhotoRowsAndOnlyAcceptsUsableLicensesAndHosts() throws Exception {
		mockRowForAlias(new PlaceImages(42L, "Type1", "http://tong.visitkorea.or.kr/primary.jpg", """
				[{"cpyrhtDivCd":"Type1","originimgurl":"https://tong.visitkorea.or.kr/extra.jpg"},
				{"cpyrhtDivCd":"Type1","originimgurl":"https://tong.visitkorea.or.kr.invalid/wrong.jpg"},
				{"cpyrhtDivCd":"Type3","originimgurl":"https://tong.visitkorea.or.kr/restricted.jpg"}]
				"""));
		var places = photos("fixture");
		try (var result = places.realPhotos("경주 월정교 [야경]", failures::incrementAndGet)) {
			verifyNoInteractions(db);
			assertEquals(List.of("https://tong.visitkorea.or.kr/primary.jpg", "https://tong.visitkorea.or.kr/extra.jpg"),
					result.limit(2).map(Studio.Photo::url).toList());
		}
		assertEquals(0, failures.get());
		remote.verify();
	}

	@Test
	void usesAreaToChooseTourApiPlaceAndKeepsPrimaryPhotoIfDetailsFail() {
		expect("apis.data.go.kr", "searchKeyword2", NO_TOUR_ITEMS);
		expect("apis.data.go.kr", "searchKeyword2", """
				{"response":{"header":{"resultCode":"0000"},"body":{"totalCount":2,"items":{"item":[
					{"title":"월정교 (야경)","addr1":"경상북도 경주시 교동","contentid":"42",
					 "cpyrhtDivCd":"Type1","firstimage":"http://tong.visitkorea.or.kr/expected.jpg"},
					{"title":"월정교","addr1":"서울특별시 중구","contentid":"43",
					 "cpyrhtDivCd":"Type1","firstimage":"https://tong.visitkorea.or.kr/wrong.jpg"}
				]}}}}
				""");
		remote.expect(request -> assertTrue(request.getURI().toString().contains("detailImage2?serviceKey=fixture&contentId=42")))
				.andRespond(withServerError());
		var result = photos("fixture").realPhotos("경주 월정교", failures::incrementAndGet).findFirst().orElseThrow();
		assertEquals("https://tong.visitkorea.or.kr/expected.jpg", result.url());
		assertEquals(1, failures.get());
		remote.verify();
	}

	@Test
	void verifiesCommonsLocationDescriptionAndLicenseAfterAnExactWikiMiss() {
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "gsrsearch=", "{\"batchcomplete\":true}");
		expect("commons.wikimedia.org", "gsrsearch=", """
				{"query":{"pages":[%s,%s,%s]}}
				""".formatted(commonsFile("correct", "경주 월정교", "cc-by-4.0"),
				commonsFile("another-city", "서울 월정교", "cc-by-4.0"),
				commonsFile("restricted", "경주 월정교", "cc-by-nc-4.0")));
		var result = photos("").realPhotos("경주 월정교", failures::incrementAndGet).toList();
		assertEquals(List.of("https://upload.wikimedia.org/correct.jpg"), result.stream().map(Studio.Photo::url).toList());
		assertEquals("https://creativecommons.org/licenses/by/4.0/", result.getFirst().licenseUrl());
		assertEquals(0, failures.get());
		remote.verify();
	}

	@Test
	void reportsApiErrorsWithoutTreatingCleanMissesAsErrors() {
		expect("apis.data.go.kr", "searchKeyword2", """
				{"response":{"header":{"resultCode":"30","resultMsg":"service unavailable"}}}
				""");
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "gsrsearch=", "{\"batchcomplete\":true}");
		assertTrue(photos("fixture").realPhotos("월정교", failures::incrementAndGet).toList().isEmpty());
		assertEquals(1, failures.get());
		remote.verify();
		remote.reset();

		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "gsrsearch=", "{\"batchcomplete\":true}");
		assertTrue(photos("").realPhotos("월정교", failures::incrementAndGet).toList().isEmpty());
		assertEquals(1, failures.get());
		remote.verify();
	}

	@Test
	void creditsTheContributorInsteadOfClaimingTheirPhotographAsOurOwn() {
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		String file = commonsFile("photo", "월정교", "cc-by-4.0")
				.replace("Creator", "본인 촬영")
				.replace("\"mime\":", "\"user\":\"ExamplePhotographer\",\"mime\":");
		expect("commons.wikimedia.org", "gsrsearch=", """
				{"batchcomplete":true,"query":{"pages":[%s]}}
				""".formatted(file));
		var result = photos("").realPhotos("월정교", failures::incrementAndGet).findFirst().orElseThrow();
		assertEquals("ExamplePhotographer", result.credit());
		assertEquals(0, failures.get());
		remote.verify();
	}

	@Test
	void triesTheSeparateCommonsFileIndexWhenFullTextSearchIsBusy() {
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "gsrsearch=", """
				{"error":{"code":"cirrussearch-too-busy-error"}}
				""");
		expect("commons.wikimedia.org", "gapprefix=", """
				{"batchcomplete":true,"query":{"pages":[%s,%s]}}
				""".formatted(commonsFile("wrong", "다른 곳", "cc-by-4.0"), commonsFile("exact", "월정교", "cc-by-4.0")));
		var results = photos("").realPhotos("월정교", failures::incrementAndGet).toList();
		assertEquals(List.of("https://upload.wikimedia.org/exact.jpg"), results.stream().map(Studio.Photo::url).toList());
		assertEquals(0, failures.get());
		remote.verify();
	}

	@Test
	void reportsFailureIfBothCommonsIndexesAreDown() {
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "gsrsearch=", """
				{"error":{"code":"cirrussearch-too-busy-error"}}
				""");
		remote.expect(r -> assertTrue(r.getURI().getQuery().contains("gapprefix="))).andRespond(withServerError());
		assertTrue(photos("").realPhotos("월정교", failures::incrementAndGet).toList().isEmpty());
		assertEquals(1, failures.get());
		remote.verify();
	}

	@Test
	void verifiesUntrustedCandidateLabelsBeforeLookup() {
		when(destinations.place("unregistered")).thenThrow(new TravelDestination.Required());
		assertThrows(TravelDestination.Required.class, () -> photos("").candidates("unregistered"));
		verifyNoInteractions(db);
		remote.verify();
	}

	@Test void looksForARealTimeSpecificPhotoWithoutSendingSceneText() {
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "night", """
				{"query":{"pages":[%s]}}
				""".formatted(commonsFile("night", "경주 월정교 야경", "cc-by-4.0")));
		expect("commons.wikimedia.org", "gsrsearch=", """
				{"query":{"pages":[]}}
				""");
		var photos = photos("").realPhotos("월정교", ShotLight.NIGHT, failures::incrementAndGet).toList();
		assertEquals(1, photos.size());
		assertTrue(photos.getFirst().url().endsWith("night.jpg"));
		assertEquals(0, failures.get());
		remote.verify();
	}

	@Test void leavesBudgetForAnActualNightPhotoAndSkipsTheBroadSearchAfterAMatch() throws Exception {
		mockRowForAlias(new PlaceImages(42L, null, null, java.util.stream.IntStream.range(0, 18)
				.mapToObj(i -> """
						{"cpyrhtDivCd":"Type1","originimgurl":"https://tong.visitkorea.or.kr/day-%s.jpg"}
						""".formatted(i))
				.collect(java.util.stream.Collectors.joining(",", "[", "]"))));
		expect("ko.wikipedia.org", "titles=", NO_WIKI_PAGE);
		expect("commons.wikimedia.org", "night", """
				{"query":{"pages":[%s]}}
				""".formatted(commonsFile("night", "경주 월정교 야경", "cc-by-4.0")));
		try (var candidates = photos("").realPhotos("월정교", ShotLight.NIGHT, failures::incrementAndGet)) {
			var result = candidates.limit(16).iterator();
			boolean night = false;
			while (!night && result.hasNext()) night = result.next().url().endsWith("night.jpg");
			assertTrue(night);
		}
		assertEquals(0, failures.get());
		remote.verify();
	}

	private PlacePhotos photos(String key) {
		return new PlacePhotos(new TourismPlaceRepository(db, JsonMapper.builder().build()), new ObjectMapper(), destinations, key, web.build());
	}

	private void expect(String host, String uriPart, String body) {
		remote.expect(request -> {
			assertEquals(host, request.getURI().getHost());
			assertTrue(request.getURI().toString().contains(uriPart));
		}).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
	}

	private void mockRowForAlias(PlaceImages row) {
		when(db.photos(anyString(), anyString(), eq(true), anyString())).thenReturn(List.of(row));
	}

	private static String commonsFile(String filename, String caption, String license) {
		return """
				{"title":"File:월정교 %1$s.jpg","imageinfo":[{"mime":"image/jpeg",
				  "thumburl":"https://upload.wikimedia.org/%1$s.jpg",
				  "descriptionurl":"https://commons.wikimedia.org/wiki/File:%1$s.jpg",
				  "extmetadata":{"Artist":{"value":"Creator"},"ImageDescription":{"value":"%2$s"},
				    "License":{"value":"%3$s"},"LicenseShortName":{"value":"Creative Commons"}}}]}
				""".formatted(filename, caption, license);
	}
}
