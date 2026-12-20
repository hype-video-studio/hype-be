package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalIdeaPlannerTest {
	private final LocalPlaces places = new LocalPlaces();
	private final LocalIdeaPlanner planner = new LocalIdeaPlanner(places, mock(CityPromotionCatalog.class));

	LocalIdeaPlannerTest() throws IOException {}

	@Test void everydayStoriesStayOnTopicAcrossAllThreeChoices() {
		for (String subject : List.of("비 오는 날 집에서 즐기는 따뜻한 차 한 잔", "창가에서 내리는 핸드드립 커피", "내 반려견의 하루", "새 키보드 조립")) {
			var ideas = planner.plan(subject).ideas();
			assertEquals(3, ideas.stream().map(FlowIdeas.Idea::title).distinct().count());
			assertEquals(3, ideas.stream().map(FlowIdeas.Idea::hook).distinct().count());
			for (var idea : ideas) {
				assertTrue(idea.treatment().placeholders());
				assertTrue(idea.treatment().photos().isEmpty());
				assertEquals(4, idea.itinerary().stream().distinct().count());
				assertTrue(idea.treatment().choices().containsAll(idea.itinerary()));
				assertFalse(idea.toString().matches(".*(어디일까요|여행자|첫 여행|관광지|첫 번째 정거장|가까이 본 풍경|걷는 사람의 시선).*"));
				if (subject.contains("차 한 잔")) {
					assertTrue(idea.title().contains("차"));
					assertTrue(idea.itinerary().stream().anyMatch(s -> s.contains("찻") || s.contains("차")));
					assertTrue(idea.toString().contains("빗"));
				}
			}
		}
	}

	@Test void aVehicleIsNotABeverageAndLongTitlesKeepTheSubject() {
		var vehicle = planner.plan("주차장에서 자동차 정비하는 방법");
		assertFalse(vehicle.toString().contains("찻잔"));
		for (var i : planner.plan("🎨".repeat(900) + " 그림 그리기").ideas()) {
			assertTrue(i.title().length() <= 100);
			assertTrue(i.title().contains("그림"));
			assertTrue(i.itinerary().stream().allMatch(stop -> stop.length() <= 60));
		}
	}

	@Test void sceneGuidanceSurvivesStorageWithoutChangingOlderTravelChoices() {
		var mapper = new ObjectMapper();
		var tea = planner.plan("집에서 홍차를 우리는 오후");
		var stored = mapper.readValue(mapper.writeValueAsString(tea), FlowIdeas.class);
		assertEquals(tea, stored);
		for (var card : stored.ideas()) {
			assertEquals(12, card.treatment().shots().size());
			assertTrue(card.treatment().shots().keySet().containsAll(card.treatment().choices()));
			assertEquals(4, card.itinerary().stream().map(card.treatment().shots()::get).map(FlowIdeas.Shot::scene).distinct().count());
			assertEquals(4, card.itinerary().stream().map(card.treatment().shots()::get).map(FlowIdeas.Shot::motion).distinct().count());
		}
		var travel = planner.plan("강릉 안목해변에서 커피 한 잔");
		var json = mapper.writeValueAsString(travel);
		assertFalse(json.contains("\"shots\""));
		assertTrue(travel.ideas().stream().allMatch(card -> card.treatment().photos().containsKey("안목해변")));
		assertEquals(travel, mapper.readValue(json, FlowIdeas.class));
	}

	@Test void galleryHasNoMissingPlaceOrPhoto() throws IOException {
		for (var place : places.all()) {
			assertTrue(place.source().startsWith("https://tong.visitkorea.or.kr/cms/"));
			try (var input = place.resource().getInputStream()) {
				var image = javax.imageio.ImageIO.read(input);
				assertNotNull(image);
				assertTrue(image.getWidth() > 240 && image.getHeight() > 240);
			}
			assertEquals(place, places.find(place.label()).orElseThrow());
		}
	}

	@Test void sixDestinationsHaveDistinctVisualRoutesAndOpeningShots() {
		for (var city : List.of("부산", "경주", "서울", "강릉", "전주", "제주")) {
			var ideas = planner.plan(city + " 30초 관광 홍보 영상").ideas();
			assertEquals(12, ideas.stream().flatMap(i -> i.itinerary().stream()).distinct().count(), city);
			assertEquals(3, ideas.stream().map(FlowIdeas.Idea::hook).distinct().count());
			for (var idea : ideas) {
				assertEquals(12, idea.treatment().photos().size());
				assertTrue(idea.itinerary().stream().allMatch(idea.treatment().photos()::containsKey));
				assertFalse(idea.treatment().placeholders());
			}
		}
	}

	@Test void specificPlaceAndMoodSurvivePlanningAndUnmatchedTopicsStayHonest() {
		var night = planner.plan("야경을 담은 부산 광안리 쇼츠").ideas();
		assertEquals("빛과 여운", night.getFirst().treatment().style());
		assertTrue(night.stream().allMatch(idea -> idea.itinerary().getFirst().equals("광안리해수욕장")));
		var train = planner.plan("강릉 기차여행").ideas();
		assertEquals("정동진역", train.getFirst().itinerary().getFirst());
		var heritage = planner.plan("첨성대와 함께 역사 산책").ideas();
		assertEquals("경주 첨성대", heritage.getFirst().itinerary().getFirst());
		assertEquals("걷는 사람의 시선", heritage.getFirst().treatment().style());
		var other = planner.plan("내 반려견의 하루").ideas().getFirst();
		assertTrue(other.treatment().placeholders());
		assertTrue(other.treatment().photos().isEmpty());
		assertTrue(other.title().contains("반려견"));
	}

	@Test void followsOrderedNamesAndIgnoresContainedMatches() {
		for (var idea : planner.plan("부산 광안리에서 해운대로 가는 길").ideas())
			assertEquals(List.of("광안리해수욕장", "해운대해수욕장"), idea.itinerary().subList(0, 2));
		for (var idea : planner.plan("서울 DDP에서 북촌과 경복궁으로").ideas())
			assertEquals(List.of("동대문디자인플라자(DDP)", "북촌한옥마을 감고당길", "경복궁"), idea.itinerary().subList(0, 3));
		var line = planner.plan("해운대 블루라인파크에서 경주 월정교까지").ideas().getFirst();
		assertEquals(List.of("해운대 블루라인파크", "월정교"), line.itinerary().subList(0, 2));
		var beach = planner.plan("강릉 안목해변에서 경포대로").ideas().getFirst();
		assertEquals(List.of("안목해변", "강릉 경포대"), beach.itinerary().subList(0, 2));
		assertTrue(planner.plan("모르는 경우도 있어").ideas().getFirst().treatment().placeholders());
		assertEquals("우도", planner.plan("제주 우도 여행").ideas().getFirst().itinerary().getFirst());
	}

	@Test void prioritizesNamedPlacesOutsideTheGalleryBeforeReducingTheChoices() {
		var city = mock(CityPromotionCatalog.class);
		var hint = new CityPromotionCatalog.SearchHint("포항", List.of(), "37", "포항시");
		when(city.localHint(anyString())).thenReturn(java.util.Optional.of(hint));
		when(city.localCandidates(hint)).thenReturn(List.of("가", "나", "다", "라", "마", "바", "사",
				"아", "자", "차", "카", "타", "영일대해수욕장", "호미곶 해맞이광장", "호미곶 등대"));
		var idea = new LocalIdeaPlanner(places, city).plan("포항 호미곶과 영일대").ideas().getFirst();
		assertEquals(List.of("호미곶 해맞이광장", "영일대해수욕장"), idea.itinerary().subList(0, 2));
		assertEquals(12, idea.treatment().choices().size());
		assertTrue(idea.treatment().photos().isEmpty());
	}
}
