package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.trendswhat.hypebe.flow.domain.PlaceImages;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class TourismPlaceRepository {
	private final JdbcClient db;
	private final JsonMapper json;

	public TourismPlaceRepository(JdbcClient db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public List<Map<String, Object>> evidence(String region, List<String> keywords, Optional<CityPromotionCatalog.SearchHint> hint) {
		return db.sql("""
				SELECT title, address, LEFT(overview, 500) AS overview, LEFT(CAST(visit_info AS CHAR), 800) AS visit_info, score
				FROM tourism_places p
				CROSS JOIN LATERAL (
				    SELECT COALESCE(SUM(
				        6 * (LOCATE(k.word, p.title) > 0) + 2 * (LOCATE(k.word, COALESCE(p.overview,'')) > 0)
				        + (LOCATE(k.word, COALESCE(CAST(p.visit_info AS CHAR),'')) > 0)
				    ), 0) AS score
				    FROM JSON_TABLE(:keywords, '$[*]' COLUMNS(word VARCHAR(120) PATH '$')) k
				    WHERE k.word <> ''
				) matches_by_keyword
				WHERE (:regionCode = '' OR region_code = :regionCode)
				  AND (:district = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = :district)
				  AND (:regionCode <> '' OR :region = '' OR LOCATE(:region, p.address) > 0 OR LOCATE(:region, p.title) > 0)
				  AND (:region <> '' OR score > 0 OR JSON_LENGTH(:keywords) = 0)
				ORDER BY score DESC, source_modified_at DESC, content_id LIMIT 10
				""").param("keywords", json.writeValueAsString(keywords)).param("region", region)
				.param("regionCode", hint.map(CityPromotionCatalog.SearchHint::code).orElse(""))
				.param("district", hint.map(CityPromotionCatalog.SearchHint::district).orElse(""))
				.query().listOfRows();
	}

	public List<PlaceImages> photos(String name, String region, boolean ignoreAnnotations, String annotations) {
		return db.sql("""
				SELECT content_id, image_url, image_license, images FROM tourism_places
				WHERE REPLACE(CASE WHEN :ignoreAnnotations THEN REGEXP_REPLACE(title, :annotations, '') ELSE title END,
					' ', '') = :name
					AND (:region = '' OR REGEXP_LIKE(COALESCE(address, ''), :region))
				ORDER BY content_id LIMIT 2
				""").param("name", name).param("region", region).param("ignoreAnnotations", ignoreAnnotations)
				.param("annotations", annotations)
				.query((row, index) -> new PlaceImages(row.getLong("content_id"), row.getString("image_license"),
						row.getString("image_url"), row.getString("images"))).list();
	}
}
