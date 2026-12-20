package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class CityPromotionCatalog {
	private static final Pattern OVERVIEW = Pattern.compile(
			"^(?<area>[가-힣]+(?:\\s+[가-힣]+){0,2}?)(?:를|을|의)?\\s*(?:(?:전체(?:적(?:인|으로))?|전역|지역|도시)\\s*)?"
				+ "(?:\\d{1,2}\\s*초\\s*)?"
				+ "(?:관광\\s*|여행\\s*)?(?:홍보(?:하는)?|소개(?:하는)?|여행|관광)\\s*영상(?:을|이)?"
				+ "(?:\\s*(?:만들어\\s*줘|만들어\\s*주세요|만들고\\s*싶어|부탁해|추천해\\s*줘))?[.!?\\s]*$");
	private static final Pattern WHOLE_AREA_INTRO = Pattern.compile(
			"\\s+전체(?:를|을)?\\s+(?:한눈에\\s+)?(?:소개|홍보)하는\\s+");
	private static final Pattern REGION_SUFFIX = Pattern.compile("(통합특별시|특별자치시|특별자치도|특별시|광역시|도)$");
	private static final Pattern DISTRICT_SUFFIX = Pattern.compile("[시군구]$");
	private static final Pattern PARENS = Pattern.compile("\\s*(?:\\[[^]]*]|\\([^)]*\\))");
	private static final Pattern FRESH = Pattern.compile(
			"오늘|내일|모레|이번|올해|내년|요즘|지금|현재|최신|최근|주말|예정|개최|일정|축제|행사|공연|전시|예약|운영\\s*시간|입장료|휴무"
				+ "|(?:\\d{4}\\s*년|\\d{1,2}\\s*월)");
	private static final Pattern MULTI_AREA = Pattern.compile("비교|또는|\\s및\\s|\\s하고\\s|대비");
	private static final List<String> THEMES = List.of("여행의 첫인상", "장소를 따라 걷는 길", "여행의 여운");
	private static final List<String> MUSIC = List.of("미디엄 템포 포크", "경쾌한 인디 팝", "느린 시네마틱 어쿠스틱");

	private final JdbcClient db;

	CityPromotionCatalog(JdbcClient db) {
		this.db = db;
	}

	record Area(String code, String province, String district) {
		String label() {
			return district.isEmpty() ? REGION_SUFFIX.matcher(province).replaceFirst("") : DISTRICT_SUFFIX.matcher(district).replaceFirst("");
		}

		boolean matches(String subject) {
			var provinceAlias = REGION_SUFFIX.matcher(province).replaceFirst("");
			if (district.isEmpty()) return subject.equals(province) || subject.equals(provinceAlias)
					|| (province.endsWith("시") && subject.equals(provinceAlias + "시"));
			var districtAlias = DISTRICT_SUFFIX.matcher(district).replaceFirst("");
			return subject.equals(district) || subject.equals(districtAlias)
					|| subject.equals(province + " " + district) || subject.equals(province + " " + districtAlias)
					|| subject.equals(provinceAlias + " " + district) || subject.equals(provinceAlias + " " + districtAlias);
		}
	}

	record Place(long id, String name, String category, String district) {
		String label() { return PARENS.matcher(name).replaceAll("").strip(); }
	}

	public record SearchHint(String area, List<String> keywords, String code, String district) {}
	record Landmark(String title, String address, String overview) {}

	Optional<FlowIdeas> ideasFor(String prompt) {
		return routesFor(prompt).map(routes -> {
			var ideas = new ArrayList<FlowIdeas.Idea>();
			for (int index = 0; index < routes.places().size(); index++) {
				var stops = routes.places().get(index);
				var itinerary = stops.stream().map(Place::label).collect(Collectors.joining(" → "));
				var label = routes.area().label();
				var title = label + ", " + THEMES.get(index);
				var names = stops.stream().map(Place::name).toList();
				var lyrics = List.of("첫 장면을 여는 " + stops.getFirst().label(),
						stops.get(1).label() + "에서 이어지는 발걸음", stops.getLast().label() + "에 남는 " + label + "의 시간");
				ideas.add(new FlowIdeas.Idea(FlowIdeas.Kind.values()[index], label + " " + THEMES.get(index), title,
						itinerary, new FlowIdeas.Lyrics(title, MUSIC.get(index), lyrics), names));
			}
			return new FlowIdeas(ideas);
		});
	}

	// Saved cards created before itineraries were persisted can still use the current area plan.
	public List<String> placesFor(String prompt, String kind) {
		return routesFor(prompt).map(routes -> {
			int index = switch (kind) {
				case "kind2" -> 1;
				case "kind3" -> 2;
				default -> 0;
			};
			return routes.places().get(index).stream().map(Place::name).toList();
		}).orElseGet(List::of);
	}

	static boolean needsFreshSources(String prompt) { return FRESH.matcher(prompt).find(); }

	Optional<Landmark> exactLandmark(String prompt, Optional<SearchHint> hint) {
		var subject = overviewSubject(prompt);
		if (subject.isEmpty()) return Optional.empty();
		String phrase = subject.get();
		if (hint.isPresent() && hint.get().keywords().isEmpty()) return Optional.empty();
		var area = hint.map(SearchHint::area).orElse("");
		var finds = exactTitle(phrase, area);
		if (!finds.isEmpty()) return finds.size() == 1 ? Optional.of(finds.getFirst()) : Optional.empty();
		if (hint.isEmpty()) return Optional.empty();
		var local = exactTitle(String.join(" ", hint.get().keywords()), area);
		return local.size() == 1 ? Optional.of(local.getFirst()) : Optional.empty();
	}

	record EditorPlace(String name, String area) {}

	// Look up names only. This must not download the image or contact a photo provider.
	List<EditorPlace> searchForEditor(String query) {
		var parts = query.split("\\s+", 2);
		var area = parts.length == 2 ? parts[0] : "";
		var match = parts[parts.length - 1].replaceAll("\\s+", "");
		return db.sql("""
				SELECT title, SUBSTRING_INDEX(TRIM(COALESCE(address, '')), ' ', 2) AS locality
				FROM tourism_places
				WHERE CHAR_LENGTH(title) BETWEEN 2 AND 100
				  AND (LOCATE(:full, REPLACE(title, ' ', '')) > 0
				    OR (:area <> '' AND LOCATE(:area, SUBSTRING_INDEX(TRIM(address), ' ', 2)) > 0
				      AND LOCATE(:name, REPLACE(title, ' ', '')) > 0))
				ORDER BY (REPLACE(title, ' ', '') = :full) DESC, (REPLACE(title, ' ', '') = :name) DESC,
				    CHAR_LENGTH(title), content_id
				LIMIT 32
				""").param("full", query.replaceAll("\\s+", "")).param("area", area).param("name", match)
				.query((row, index) -> new EditorPlace(row.getString("title").split(" \\[", 2)[0].strip(),
						row.getString("locality"))).list();
	}

	Optional<String> registeredName(String value) {
		return db.sql("""
				SELECT title FROM tourism_places WHERE CHAR_LENGTH(title) BETWEEN 2 AND 160
				  AND (title = :value OR ((LOCATE('(', title) > 0 OR LOCATE('[', title) > 0)
				    AND TRIM(REGEXP_REPLACE(title, :annotations, '')) = :value))
				ORDER BY content_id LIMIT 10
				""").param("value", value).param("annotations", PARENS.pattern()).query(String.class).list().stream()
				.flatMap(title -> java.util.stream.Stream.of(title, PARENS.matcher(title).replaceAll("").strip()))
				.filter(value::equals).findFirst();
	}

	private List<Landmark> exactTitle(String title, String area) {
		return db.sql("""
				SELECT title, address, LEFT(COALESCE(overview, ''), 500) AS overview FROM tourism_places
				WHERE REPLACE(TRIM(SUBSTRING_INDEX(title, ' [', 1)), ' ', '') = :title
				  AND (:area = '' OR LOCATE(:area, address) > 0)
				  AND COALESCE(address, '') <> '' AND CHAR_LENGTH(title) BETWEEN 2 AND 100
				ORDER BY content_id LIMIT 2
				""").param("title", title.replace(" ", "")).param("area", area)
				.query((row, index) -> new Landmark(row.getString("title"), row.getString("address"),
						row.getString("overview"))).list();
	}

	Optional<SearchHint> searchHint(String prompt) {
		if (MULTI_AREA.matcher(prompt).find()) return Optional.empty();
		var words = prompt.strip().replaceAll("[,;!?]", " ").split("\\s+");
		var areas = areas();
		for (int count = Math.min(2, words.length); count >= 1; count--) {
			var lead = String.join(" ", java.util.Arrays.copyOf(words, count)).replaceFirst("(에서|으로|의|를|을)$", "");
			var area = resolve(lead, areas);
			if (area.isEmpty()) continue;
			var keywords = java.util.Arrays.stream(words).skip(count)
					.map(word -> word.replaceFirst("(에서|으로|의|를|을)$", ""))
					.filter(word -> word.matches("[가-힣]{2,16}"))
					.filter(word -> !List.of("관광", "여행", "홍보", "소개", "영상", "홍보영상", "여행영상", "만들어줘", "추천해줘", "추천").contains(word))
					.distinct().limit(6).toList();
			var location = area.get();
			if (keywords.stream().map(word -> resolve(word, areas)).flatMap(Optional::stream)
					.anyMatch(other -> !location.code().equals(other.code()))) return Optional.empty();
			return Optional.of(new SearchHint(location.district().isEmpty() ? location.label() : location.district(),
					keywords, location.code(), location.district()));
		}
		return Optional.empty();
	}

	Optional<SearchHint> localHint(String prompt) {
		var places = areas();
		var words = LocalPlaceNames.terms(prompt);
		var location = localArea(words, places);
		if (location.isPresent()) return location;
		// A registered multi-word landmark can be used without its city, e.g. 성수동 카페거리.
		var name = prompt.replaceAll("\\s+", "");
		if (name.length() >= 3 && name.length() <= 80 && !words.contains(name)) {
			var whole = localLandmark(List.of(name));
			if (whole.isPresent()) return whole;
		}
		return localLandmark(words);
	}

	static Optional<SearchHint> localArea(List<String> words, List<Area> places) {
		// Prefer a named district within a province. In this snapshot the former Gwangju
		// city districts share a region with Jeonnam, and Gyeonggi has its own 광주시.
		for (int i = 0; i + 1 < words.size(); i++) {
			var pair = resolve(words.get(i) + " " + words.get(i + 1), places);
			if (pair.isPresent()) {
				var local = pair.get();
				return Optional.of(new SearchHint(local.label(), List.of(), local.code(), local.district()));
			}
		}
		for (var word : words) {
			if (word.equals("광주") || word.equals("광주광역시")) {
				var city = places.stream().filter(a -> a.province().equals("전남광주통합특별시") && a.district().endsWith("구")).findFirst();
				if (city.isPresent()) return Optional.of(new SearchHint("광주", List.of(), city.get().code(), ""));
			}
			var area = resolve(word, places);
			if (area.isPresent()) {
				var local = area.get();
				return Optional.of(new SearchHint(local.label(), List.of(), local.code(), local.district()));
			}
		}
		return Optional.empty();
	}

	private Optional<SearchHint> localLandmark(List<String> words) {
		// A landmark such as 도담삼봉 can stand alone. A single national park
		// may span several districts. Never infer a region across unrelated hits.
		var names = new HashSet<String>();
		for (var word : words) {
			if (word.length() < 3 || word.length() > 80) continue;
			names.add(word);
			if (word.endsWith("산")) names.add(word + "국립공원");
		}
		if (names.isEmpty()) return Optional.empty();
		record Location(String code, String province, String district, String name) {}
		var matches = db.sql("""
				SELECT DISTINCT region_code, SUBSTRING_INDEX(TRIM(address), ' ', 1) AS province,
				       SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) AS district,
				       REPLACE(TRIM(SUBSTRING_INDEX(SUBSTRING_INDEX(title, ' [', 1), '(', 1)), ' ', '') AS place_name
				FROM tourism_places WHERE image_license = 'Type1' AND address LIKE '% %'
				  AND REPLACE(TRIM(SUBSTRING_INDEX(SUBSTRING_INDEX(title, ' [', 1), '(', 1)), ' ', '') IN (:names)
				""").param("names", names).query((row, index) -> new Location(row.getString("region_code"),
						row.getString("province"), row.getString("district"), row.getString("place_name"))).list();
		if (matches.isEmpty()) return Optional.empty();
		var first = matches.getFirst();
		if (first.code() == null || !matches.stream().allMatch(loc -> first.code().equals(loc.code()))) return Optional.empty();
		if (matches.stream().allMatch(loc -> first.district().equals(loc.district()))) {
			return Optional.of(new SearchHint(DISTRICT_SUFFIX.matcher(first.district()).replaceFirst(""), List.of(),
					first.code(), first.district()));
		}
		if (first.name().endsWith("국립공원") && matches.stream().allMatch(loc -> first.name().equals(loc.name()))) {
			return Optional.of(new SearchHint(REGION_SUFFIX.matcher(first.province()).replaceFirst(""), List.of(), first.code(), ""));
		}
		return Optional.empty();
	}

	// Match an explicitly requested street by name only. This does not authorize
	// its image or add other unlicensed images to local suggestions.
	List<String> localStreetNames(SearchHint area, List<String> words) {
		var names = new HashSet<String>();
		for (var word : words) {
			if (word.length() < 3 || word.length() > 80 || !(word.endsWith("로") || word.endsWith("길"))) continue;
			names.add(word + "거리");
			names.add(area.area() + word + "거리");
		}
		if (names.isEmpty()) return List.of();
		return db.sql("""
				SELECT DISTINCT title FROM tourism_places WHERE region_code = :region
				  AND (:district = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = :district)
				  AND REPLACE(TRIM(title), ' ', '') IN (:names) AND CHAR_LENGTH(title) <= 80
				""").param("region", area.code()).param("district", area.district())
				.param("names", names).query(String.class).list();
	}

	record Candidate(String name, String category) {}

	List<Candidate> localCandidates(SearchHint area) {
		return db.sql("""
				SELECT title, COALESCE(category_3, '') AS category FROM tourism_places WHERE region_code = :region
				  AND (:district = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = :district)
				  AND (:cityOnly = FALSE OR SUBSTRING_INDEX(TRIM(address), ' ', 2) LIKE '%구')
				  AND image_license = 'Type1' AND CHAR_LENGTH(title) BETWEEN 2 AND 80
				ORDER BY content_id
				""").param("region", area.code()).param("district", area.district())
				.param("cityOnly", area.area().equals("광주") && area.district().isEmpty())
				.query((row, index) -> new Candidate(PARENS.matcher(row.getString("title")).replaceAll("").strip(),
						row.getString("category"))).list().stream().filter(place -> !place.name().isBlank())
				.distinct().toList();
	}

	private record Routes(Area area, List<List<Place>> places) {}

	private Optional<Routes> routesFor(String prompt) {
		var subject = overviewSubject(prompt);
		if (subject.isEmpty()) return Optional.empty();
		return resolve(subject.get(), areas()).flatMap(area -> {
			var candidates = db.sql("""
					SELECT content_id, title, COALESCE(category_2, '') AS category,
					       SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) AS locality
					FROM tourism_places
					WHERE region_code = :region
					  AND (:district = '' OR SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(address), ' ', 2), ' ', -1) = :district)
					  AND image_license = 'Type1' AND COALESCE(image_url, '') <> ''
					  AND COALESCE(address, '') <> '' AND CHAR_LENGTH(title) BETWEEN 2 AND 100
					ORDER BY (LEFT(title, CHAR_LENGTH(:label)) = :label) DESC, content_id
					""").param("region", area.code()).param("district", area.district()).param("label", area.label())
					.query((row, index) -> new Place(row.getLong("content_id"), row.getString("title"),
							row.getString("category"), row.getString("locality"))).list();
			var routes = distinctRoutes(candidates);
			return routes.isEmpty() ? Optional.empty() : Optional.of(new Routes(area, routes));
		});
	}

	static Optional<String> overviewSubject(String prompt) {
		var normalized = WHOLE_AREA_INTRO.matcher(prompt.strip()).replaceFirst(" 전체 ");
		var match = OVERVIEW.matcher(normalized);
		return match.matches() && !needsFreshSources(prompt)
				? Optional.of(match.group("area").replaceAll("\\s+", " ").replaceFirst("(를|을|의)$", "")) : Optional.empty();
	}

	private List<Area> areas() {
		return db.sql("""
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
				SELECT address_counts.region_code, address_counts.province, locality
				FROM address_counts JOIN matching_codes USING (region_code, province)
				WHERE rank_by_count = 1
				""").query((row, index) -> new Area(row.getString("region_code"), row.getString("province"), row.getString("locality"))).list();
	}

	static Optional<Area> resolve(String subject, List<Area> addresses) {
		var matches = new LinkedHashMap<String, Area>();
		for (var address : addresses) {
			var province = new Area(address.code(), address.province(), "");
			if (province.matches(subject)) matches.put(address.code() + "/", province);
			if (DISTRICT_SUFFIX.matcher(address.district()).find() && address.matches(subject)) {
				matches.put(address.code() + "/" + address.district(), address);
			}
		}
		if (matches.size() == 1) return matches.values().stream().findFirst();
		// A short island name such as "제주" can share an alias with its capital city.
		var wholeRegion = matches.values().stream().filter(area -> area.district().isEmpty()).findFirst();
		return wholeRegion.filter(region -> matches.values().stream().allMatch(area -> region.code().equals(area.code())));
	}

	static List<List<Place>> distinctRoutes(List<Place> candidates) {
		var seen = new HashSet<String>();
		var unique = candidates.stream().filter(place -> seen.add(place.label().replaceAll("[^\\p{L}\\p{N}]", ""))).toList();
		if (unique.size() < 3) return List.of();
		var available = new ArrayList<>(unique);
		var routes = new ArrayList<List<Place>>();
		int size = available.size() >= 12 ? 4 : 3;
		for (int route = 0; route < 3; route++) {
			if (available.size() < size) {
				for (int offset = 0; offset < unique.size(); offset++) {
					var place = unique.get((route + offset) % unique.size());
					if (!available.contains(place)) available.add(place);
				}
			}
			var itinerary = new ArrayList<Place>();
			var categories = new HashSet<String>();
			var districts = new HashSet<String>();
			for (int stop = 0; stop < size; stop++) {
				var next = available.stream().filter(place -> !categories.contains(place.category()) && !districts.contains(place.district()))
						.findFirst().or(() -> available.stream().filter(place -> !categories.contains(place.category())).findFirst())
						.orElseGet(available::getFirst);
				itinerary.add(next);
				categories.add(next.category());
				districts.add(next.district());
				available.remove(next);
			}
			routes.add(List.copyOf(itinerary));
		}
		return List.copyOf(routes);
	}
}
