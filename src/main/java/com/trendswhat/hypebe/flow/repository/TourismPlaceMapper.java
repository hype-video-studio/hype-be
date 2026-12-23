package com.trendswhat.hypebe.flow.repository;

import java.util.List;

import com.trendswhat.hypebe.flow.domain.PlaceImages;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TourismPlaceMapper {

	@Select("""
			SELECT title, address, LEFT(overview, 500) AS overview, LEFT(CAST(visit_info AS CHAR), 800) AS visit_info, score
			FROM tourism_places p
			CROSS JOIN LATERAL (
			    SELECT COALESCE(SUM(
			        6 * (LOCATE(k.word, p.title) > 0) + 2 * (LOCATE(k.word, COALESCE(p.overview,'')) > 0)
			        + (LOCATE(k.word, COALESCE(CAST(p.visit_info AS CHAR),'')) > 0)
			    ), 0) AS score
			    FROM JSON_TABLE(#{keywords}, '$[*]' COLUMNS(word VARCHAR(120) PATH '$')) k
			    WHERE k.word <> ''
			) matches_by_keyword
			WHERE (#{regionCode} = '' OR region_code = #{regionCode})
			  AND (#{district} = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = #{district})
			  AND (#{regionCode} <> '' OR #{region} = '' OR LOCATE(#{region}, p.address) > 0 OR LOCATE(#{region}, p.title) > 0)
			  AND (#{region} <> '' OR score > 0 OR JSON_LENGTH(#{keywords}) = 0)
			ORDER BY score DESC, source_modified_at DESC, content_id LIMIT 10
			""")
	List<java.util.Map<String, Object>> evidence(String keywords, String region, String regionCode, String district);

	@Select("""
			SELECT content_id, image_url AS url, image_license AS license, images FROM tourism_places
			WHERE REPLACE(CASE WHEN #{ignoreAnnotations} THEN REGEXP_REPLACE(title, #{annotations}, '') ELSE title END,
				' ', '') = #{name}
				AND (#{region} = '' OR REGEXP_LIKE(COALESCE(address, ''), #{region}))
			ORDER BY content_id LIMIT 2
			""")
	List<PlaceImages> photos(String name, String region, boolean ignoreAnnotations, String annotations);
}
