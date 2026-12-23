package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.trendswhat.hypebe.flow.domain.PlaceImages;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class TourismPlaceRepository {
	private final TourismPlaceMapper db;
	private final JsonMapper json;

	public TourismPlaceRepository(TourismPlaceMapper db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public List<Map<String, Object>> evidence(String region, List<String> keywords, Optional<CityPromotionCatalog.SearchHint> hint) {
		return db.evidence(
				json.writeValueAsString(keywords),
				region,
				hint.map(CityPromotionCatalog.SearchHint::code).orElse(""),
				hint.map(CityPromotionCatalog.SearchHint::district).orElse(""));
	}

	public List<PlaceImages> photos(String name, String region, boolean ignoreAnnotations, String annotations) {
		return db.photos(name, region, ignoreAnnotations, annotations);
	}
}
