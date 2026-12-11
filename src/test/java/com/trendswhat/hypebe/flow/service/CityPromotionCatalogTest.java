package com.trendswhat.hypebe.flow.service;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityPromotionCatalogTest {
	private static final List<CityPromotionCatalog.Area> ADDRESSES = List.of(
			new CityPromotionCatalog.Area("47", "경상북도", "경주시"),
			new CityPromotionCatalog.Area("26", "부산광역시", "해운대구"),
			new CityPromotionCatalog.Area("26", "부산광역시", "중구"),
			new CityPromotionCatalog.Area("26", "부산", "중구"),
			new CityPromotionCatalog.Area("11", "서울특별시", "중구"));

	@Test
	void resolvesTheSameCityWideRequestRulesAcrossDifferentRegions() {
		assertEquals("경주", CityPromotionCatalog.overviewSubject("경주 홍보영상").orElseThrow());
		assertEquals("경주", CityPromotionCatalog.overviewSubject("경주 전체를 소개하는 여행 홍보영상을 만들어줘").orElseThrow());
		assertEquals("부산", CityPromotionCatalog.overviewSubject("부산을 홍보하는 영상").orElseThrow());
		assertEquals("서울특별시", CityPromotionCatalog.overviewSubject("서울특별시 전체적인 관광 홍보 영상 만들어 줘!").orElseThrow());
		assertEquals("경주 첨성대", CityPromotionCatalog.overviewSubject("경주 첨성대 홍보영상").orElseThrow());
		assertTrue(CityPromotionCatalog.resolve("경주 첨성대", ADDRESSES).isEmpty());
		assertTrue(CityPromotionCatalog.overviewSubject("경주 12월 축제 홍보영상").isEmpty());
		assertTrue(CityPromotionCatalog.overviewSubject("경주 전체를 소개하는 이번 주말 여행 홍보영상").isEmpty());
		assertEquals("경주시", CityPromotionCatalog.resolve("경상북도 경주", ADDRESSES).orElseThrow().district());
		assertEquals("26", CityPromotionCatalog.resolve("부산", ADDRESSES).orElseThrow().code());
		assertTrue(CityPromotionCatalog.resolve("중구", ADDRESSES).isEmpty());
		assertEquals("서울특별시", CityPromotionCatalog.resolve("서울 중구", ADDRESSES).orElseThrow().province());
	}

	@Test
	void makesThreeCityWideRoutesWithDifferentVerifiedStopsWhenEnoughAreAvailable() {
		var places = IntStream.rangeClosed(1, 12)
				.mapToObj(id -> new CityPromotionCatalog.Place(id, "장소 " + id, "category " + id % 4, "district " + id % 3)).toList();
		var routes = CityPromotionCatalog.distinctRoutes(places);
		assertEquals(3, routes.size());
		assertTrue(routes.stream().allMatch(route -> route.size() == 4));
		var selected = new HashSet<>(routes.stream().flatMap(List::stream).map(CityPromotionCatalog.Place::id).toList());
		assertEquals(12, selected.size());
		assertTrue(CityPromotionCatalog.distinctRoutes(places.subList(0, 2)).isEmpty());
		assertTrue(CityPromotionCatalog.distinctRoutes(places.subList(0, 3)).stream()
				.allMatch(route -> route.stream().distinct().count() == 3));
	}

	@Test
	void onlySkipsWebWhenStableEvidenceCoversTheRequest() {
		assertTrue(CityPromotionCatalog.needsFreshSources("부산 이번 주말 축제 일정"));
		assertTrue(CityPromotionCatalog.needsFreshSources("수원 화성 운영 시간"));
		assertFalse(CityPromotionCatalog.needsFreshSources("부산 해안 여행 홍보영상"));
		var request = new TourismIdeaGenerator.Search("경주시", List.of("첨성대"));
		List<Map<String, Object>> single = List.of(Map.of("title", "경주 첨성대 [안내]", "overview", "신라 시대 유적", "score", 6));
		assertTrue(TourismIdeaGenerator.hasEnoughEvidence("경주 첨성대 홍보영상", request, single));
		assertFalse(TourismIdeaGenerator.hasEnoughEvidence("경주 월정교 홍보영상", request, single));
	}
}
