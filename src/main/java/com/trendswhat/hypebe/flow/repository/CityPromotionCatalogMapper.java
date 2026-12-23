package com.trendswhat.hypebe.flow.repository;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CityPromotionCatalogMapper {

	record SearchForEditorRow(String title, String locality) {}

	record Location(String code, String province, String district, String name) {}

	record LocalCandidatesRow(String title, String category) {}

	@Select("""
			SELECT title, SUBSTRING_INDEX(TRIM(COALESCE(address, '')), ' ', 2) AS locality
			FROM tourism_places
			WHERE CHAR_LENGTH(title) BETWEEN 2 AND 100
			  AND (LOCATE(#{full}, REPLACE(title, ' ', '')) > 0
			    OR (#{area} <> '' AND LOCATE(#{area}, SUBSTRING_INDEX(TRIM(address), ' ', 2)) > 0
			      AND LOCATE(#{name}, REPLACE(title, ' ', '')) > 0))
			ORDER BY (REPLACE(title, ' ', '') = #{full}) DESC, (REPLACE(title, ' ', '') = #{name}) DESC,
			    CHAR_LENGTH(title), content_id
			LIMIT 32
			""")
	List<SearchForEditorRow> searchForEditor(String full, String area, String name);

	@Select("""
			SELECT title FROM tourism_places WHERE CHAR_LENGTH(title) BETWEEN 2 AND 160
			  AND (title = #{value} OR ((LOCATE('(', title) > 0 OR LOCATE('[', title) > 0)
			    AND TRIM(REGEXP_REPLACE(title, #{annotations}, '')) = #{value}))
			ORDER BY content_id LIMIT 10
			""")
	List<String> registeredName(String value, String annotations);

	@Select("""
			SELECT title, address, LEFT(COALESCE(overview, ''), 500) AS overview FROM tourism_places
			WHERE REPLACE(TRIM(SUBSTRING_INDEX(title, ' [', 1)), ' ', '') = #{title}
			  AND (#{area} = '' OR LOCATE(#{area}, address) > 0)
			  AND COALESCE(address, '') <> '' AND CHAR_LENGTH(title) BETWEEN 2 AND 100
			ORDER BY content_id LIMIT 2
			""")
	List<CityPromotionCatalog.Landmark> exactTitle(String title, String area);

	@Select("""
			<script>
			SELECT DISTINCT region_code AS code, SUBSTRING_INDEX(TRIM(address), ' ', 1) AS province,
			       SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) AS district,
			       REPLACE(TRIM(SUBSTRING_INDEX(SUBSTRING_INDEX(title, ' [', 1), '(', 1)), ' ', '') AS name
			FROM tourism_places WHERE image_license = 'Type1' AND address LIKE '% %'
			  AND REPLACE(TRIM(SUBSTRING_INDEX(SUBSTRING_INDEX(title, ' [', 1), '(', 1)), ' ', '') IN (<foreach collection="names" item="item" separator=",">#{item}</foreach>)
			</script>
			""")
	List<Location> locations(java.util.Set<String> names);

	@Select("""
			<script>
			SELECT DISTINCT title FROM tourism_places WHERE region_code = #{region}
			  AND (#{district} = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = #{district})
			  AND REPLACE(TRIM(title), ' ', '') IN (<foreach collection="names" item="item" separator=",">#{item}</foreach>) AND CHAR_LENGTH(title) &lt;= 80
			</script>
			""")
	List<String> localStreetNames(String region, String district, java.util.Set<String> names);

	@Select("""
			SELECT title, COALESCE(category_3, '') AS category FROM tourism_places WHERE region_code = #{region}
			  AND (#{district} = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = #{district})
			  AND (#{cityOnly} = FALSE OR SUBSTRING_INDEX(TRIM(address), ' ', 2) LIKE '%구')
			  AND image_license = 'Type1' AND CHAR_LENGTH(title) BETWEEN 2 AND 80
			ORDER BY content_id
			""")
	List<LocalCandidatesRow> localCandidates(String region, String district, boolean cityOnly);

	@Select("""
			SELECT content_id AS id, title AS name, COALESCE(category_2, '') AS category,
			       SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) AS district
			FROM tourism_places
			WHERE region_code = #{region}
			  AND (#{district} = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = #{district})
			  AND image_license = 'Type1' AND COALESCE(image_url, '') <> ''
			  AND COALESCE(address, '') <> '' AND CHAR_LENGTH(title) BETWEEN 2 AND 100
			ORDER BY (LEFT(title, CHAR_LENGTH(#{label})) = #{label}) DESC, content_id
			""")
	List<CityPromotionCatalog.Place> routesFor(String region, String district, String label);

	@Select("""
			WITH address_counts AS (
			    SELECT region_code, SUBSTRING_INDEX(TRIM(address), ' ', 1) AS province,
			           SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) AS locality,
			           COUNT(*) AS listings
			    FROM tourism_places WHERE region_code IS NOT NULL AND address LIKE '% %'
			    GROUP BY region_code, province, locality
			), province_counts AS (
			    SELECT region_code, province, SUM(listings) AS listings FROM address_counts GROUP BY region_code, province
			), matching_codes AS (
			    SELECT region_code, province,
			           DENSE_RANK() OVER (PARTITION BY province ORDER BY listings DESC) AS rank_by_count
			    FROM province_counts
			)
			SELECT address_counts.region_code AS code, address_counts.province, locality AS district
			FROM address_counts JOIN matching_codes USING (region_code, province)
			WHERE rank_by_count = 1
			""")
	List<CityPromotionCatalog.Area> areas();
}
