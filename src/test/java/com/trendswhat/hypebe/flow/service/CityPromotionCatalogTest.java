package com.trendswhat.hypebe.flow.service;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CityPromotionCatalogTest {
	@Test
	void distinguishesAnEntireCityFromASpecificAttractionOrEvent() {
		assertTrue(CityPromotionCatalog.isGyeongjuOverview("경주 홍보영상"));
		assertTrue(CityPromotionCatalog.isGyeongjuOverview("경주시 전체적인 관광 홍보 영상 만들어 줘!"));
		assertTrue(CityPromotionCatalog.isGyeongjuOverview("경주를 홍보하는 영상"));
		assertFalse(CityPromotionCatalog.isGyeongjuOverview("경주 첨성대 홍보영상"));
		assertFalse(CityPromotionCatalog.isGyeongjuOverview("경주 12월 축제 홍보영상"));
	}

	@Test
	void eachFastCardHasItsOwnTourismRoute() {
		JdbcClient db = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
		when(db.sql(anyString()).param(eq("ids"), anyList()).query(org.mockito.ArgumentMatchers.<RowMapper<CityPromotionCatalog.Place>>any()).list())
				.thenReturn(List.of(
						new CityPromotionCatalog.Place(1492402, "경주 대릉원 일원"), new CityPromotionCatalog.Place(126207, "경주 첨성대"),
						new CityPromotionCatalog.Place(128526, "경주 동궁과 월지"), new CityPromotionCatalog.Place(2603509, "월정교"),
						new CityPromotionCatalog.Place(126166, "경주 불국사 [유네스코 세계유산]"), new CityPromotionCatalog.Place(126216, "경주 석굴암"),
						new CityPromotionCatalog.Place(129778, "국립경주박물관"), new CityPromotionCatalog.Place(2658227, "경주 황리단길"),
						new CityPromotionCatalog.Place(127855, "경주 양동마을"), new CityPromotionCatalog.Place(126134, "보문호")));
		var catalog = new CityPromotionCatalog(db);
		var ideas = catalog.ideasFor("경주 홍보영상").orElseThrow().ideas();
		assertEquals(3, ideas.size());
		assertTrue(ideas.getFirst().hook().contains("대릉원 일원 → 첨성대 → 동궁과 월지 → 월정교"));
		assertTrue(ideas.stream().allMatch(idea -> idea.hook().split(" → ").length >= 3));
		assertEquals(List.of("경주 황리단길", "경주 양동마을", "보문호"),
				catalog.placesFor("경주 홍보영상", "kind3").orElseThrow().stream().map(CityPromotionCatalog.Place::name).toList());
		assertTrue(catalog.ideasFor("경주 월정교만 보여주는 홍보영상").isEmpty());
	}
}
