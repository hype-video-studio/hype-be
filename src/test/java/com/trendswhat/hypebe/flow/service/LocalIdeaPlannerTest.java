package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalIdeaPlannerTest {
	private final LocalPlaces places = new LocalPlaces();
	private final LocalIdeaPlanner planner = new LocalIdeaPlanner(places, mock(CityPromotionCatalog.class));

	LocalIdeaPlannerTest() throws IOException {}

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
}
