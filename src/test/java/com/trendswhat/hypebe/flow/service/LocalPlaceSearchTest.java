package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;

import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalPlaceSearchTest {
	private final CityPromotionCatalog catalog = mock(CityPromotionCatalog.class);
	private final LocalPlaceSearch search = new LocalPlaceSearch(new LocalPlaces(), catalog);

	LocalPlaceSearchTest() throws IOException {}

	@Test
	void emptyQueryKeepsSuggestedNamesAndDoesNotInventPhotos() {
		var treatment = new FlowIdeas.Treatment("걷기", "", "", List.of("월정교", "경주 황리단길"),
				java.util.Map.of("경주 황리단길", 1L), true);
		var idea = new FlowIdeas.Idea("idea-1", "경주", "경주", "달", null, List.of("월정교"), treatment);
		var options = search.find(List.of(idea, idea), " ");
		assertEquals(List.of("월정교", "경주 황리단길"), options.stream().map(LocalPlaceSearch.Option::name).toList());
		assertEquals(2603509L, options.getFirst().photoId());
		assertNull(options.getLast().photoId());
		assertTrue(search.find(null, "").isEmpty());
		verifyNoInteractions(catalog);
	}

	@Test
	void searchesOutsideThePlanWithRegionAndSpacingAndMergesDuplicates() {
		when(catalog.searchForEditor("경주 월 정 교")).thenReturn(
				List.of(new CityPromotionCatalog.EditorPlace("월정교", "경상북도 경주시")));
		var options = search.find(null, " 경주 월 정 교 ");
		assertEquals(List.of(new LocalPlaceSearch.Option("월정교", "경주", 2603509L)), options);
		when(catalog.searchForEditor("영도대교")).thenReturn(
				List.of(new CityPromotionCatalog.EditorPlace("영도대교", "부산광역시 영도구")));
		assertEquals(List.of(new LocalPlaceSearch.Option("영도대교", "부산광역시 영도구", null)),
				search.find(List.of(), "영도대교"));
		assertTrue(search.find(null, "나만 아는 산책길").isEmpty());
	}

	@Test
	void exactNameFirstAndResultsBounded() {
		var many = new java.util.ArrayList<CityPromotionCatalog.EditorPlace>();
		for (int i = 0; i < 29; i++) many.add(new CityPromotionCatalog.EditorPlace("산책길 " + i, "경주"));
		many.add(new CityPromotionCatalog.EditorPlace("산책길", "경주"));
		when(catalog.searchForEditor("산책길")).thenReturn(many);
		var options = search.find(null, "산책길");
		assertEquals(24, options.size());
		assertEquals("산책길", options.getFirst().name());
	}
}
