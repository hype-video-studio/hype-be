package com.trendswhat.hypebe.flow.service;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

/** Resolve a place before any project write or generation request. No network lookups. */
@Service
public class TravelDestinations {
	private final LocalPlaces gallery;
	private final CityPromotionCatalog catalog;

	public TravelDestinations(LocalPlaces gallery, CityPromotionCatalog catalog) {
		this.gallery = gallery;
		this.catalog = catalog;
	}

	record Destination(String name, List<String> stops, List<String> anchors, List<TravelTheme> themes, Map<String, String> categories) {
		boolean matches(TravelTheme theme, String name) { return theme.matches(name, categories.get(name)); }
	}
	public enum Issue { DESTINATION, DINING, CAFE, BUSINESS, NO_MATCH }
	public static final class Required extends RuntimeException {
		public final Issue issue;
		public final String suggestion;

		public Required() { this(Issue.DESTINATION, null); }
		Required(Issue issue, String suggestion) {
			this.issue = issue;
			this.suggestion = suggestion;
		}
	}
	private static final List<String> ARCHIVE_PLACES = List.of("광화문광장 터널분수", "광화문광장 세종대왕동상", "경복궁 근정전");

	public void require(String prompt) {
		resolve(prompt).orElseThrow(Required::new);
	}

	public TravelBrief brief(String prompt) {
		return TravelBrief.from(resolve(prompt).orElseThrow(Required::new), prompt);
	}

	// A valid topic can contain commentary. A place sent to a provider must be
	// an exact registered label, not a sentence containing a valid place.
	public String place(String text) {
		if (text == null || text.isBlank() || text.length() > 100 || !TravelBrief.allowed(text)) throw new Required();
		var value = text.strip();
		for (var name : ARCHIVE_PLACES) {
			if (value.equals(name) || value.equals(name.replace(" ", ""))) return value;
		}
		for (var entry : gallery.all()) {
			if (entry.label().equals(value) || entry.title().equals(value)) return value;
			if ((entry.city() + " " + entry.label()).equals(value)) return entry.city() + " " + entry.label();
		}
		return catalog.registeredName(value).orElseThrow(Required::new);
	}

	// A city alone is enough. In a sentence, require a landmark or a destination-related context
	// so homonyms such as 자동차 경주 and 스포츠 경기 do not generate a trip.
	private static final Pattern TRAVEL = Pattern.compile(
			"여행|관광|명소|가볼\\s*만|나들이|산책|둘레길|투어|코스|탐방|축제|기행|방문|구경|여정|드라이브|"
			+ "캠핑|글램핑|서핑|등산|하이킹|트레킹|떠나|가고\\s*싶|\\d{1,2}박\\s*\\d{1,2}일|\\d{1,2}일\\s*일정|"
			+ "당일치기|풍경|경치|전경|야경|노을|일출|일몰|일출봉|바다|바닷|해안|해변|해수욕|파도|갈대밭|"
			+ "단풍|벚꽃|골목|거리|마을|유적|문화재|사찰|한옥|전통시장|재래시장|야시장|맛집|카페|먹거리|기차|박물관|미술관|"
			+ "궁궐|공원|정원|수목원|자연|둘러|걷는|걸어|풍광|핫플|여름휴가|여행지|도심|도시|해돋이|해넘이");
	private static final Pattern SIMPLE = Pattern.compile(
			"(?:\\s|\\p{P}|\\d+초|(?:소개|홍보)(?:하는)?|시장|보내는|영상|숏폼|릴스|쇼츠|브이로그|만들어\\s*(?:줘|주세요)|부탁해|추천|"
			+ "하루|아침|오후|저녁|밤|봄|여름|가을|겨울|감성|풍경|주말|광역시|특별시|특별자치도|시|도|군|구|비\\s*오는\\s*날|의|에서|를|을)");

	Optional<Destination> resolve(String prompt) {
		if (prompt == null || prompt.isBlank() || prompt.length() > 2000 || !TravelBrief.allowed(prompt)) return Optional.empty();
		String compact = TravelTheme.compact(prompt);
		var issue = TravelTheme.unsupported(compact);
		if (issue == Issue.BUSINESS) throw new Required(issue, null);
		var themes = TravelTheme.requested(compact);
		var terms = LocalPlaceNames.terms(prompt);
		var matches = LocalPlaceNames.mentioned(prompt, gallery.all().stream().map(LocalPlaces.Place::label).toList(),
				name -> gallery.find(name).orElseThrow().city());
		var namedCities = matches.stream().flatMap(name -> gallery.find(name).stream()).map(LocalPlaces.Place::city).toList();
		var regions = gallery.all().stream().map(LocalPlaces.Place::city).distinct()
				.filter(city -> terms.contains(city) || namedCities.contains(city))
				.sorted(Comparator.comparingInt(city -> terms.contains(city) ? terms.indexOf(city) : Integer.MAX_VALUE)).toList();
		var choices = new LinkedHashSet<String>();
		var categories = new HashMap<String, String>();
		String region;
		if (!regions.isEmpty()) {
			region = String.join(" · ", regions);
			for (int i = 0; i < 12; i++) {
				for (String city : regions) {
					var cityStops = gallery.all().stream().filter(p -> p.city().equals(city)).toList();
					if (i < cityStops.size()) choices.add(cityStops.get(i).label());
				}
			}
			// The bundled photos are only a sample. Search the full directory before selecting the
			// twelve editable stops, including for cities that already have pictures.
			boolean findName = regions.size() == 1 && matches.isEmpty() && !simpleTopic(TRAVEL.matcher(prompt).replaceAll(""), region);
			if (findName || !themes.isEmpty() || issue != null) {
				for (String city : regions) {
					var hint = catalog.localHint(city);
					if (hint.isEmpty()) continue;
					var local = names(hint.get(), categories);
					if (findName && issue == null) matches = named(prompt, terms, hint.get(), local);
					if (!themes.isEmpty() || issue != null) choices.addAll(local);
				}
			}
		} else {
			var hint = catalog.localHint(prompt);
			if (hint.isEmpty()) {
				if (issue != null) throw new Required(issue, null);
				return Optional.empty();
			}
			region = hint.get().area();
			var local = names(hint.get(), categories);
			matches = named(prompt, terms, hint.get(), local);
			choices.addAll(local);
		}
		if (issue != null) {
			var alternative = issue == Issue.DINING ? TravelTheme.FOOD : TravelTheme.CAFE;
			boolean available = regions.size() < 2 && choices.stream().anyMatch(alternative::matches);
			throw new Required(issue, available ? region + " " + alternative.label : null);
		}
		if (matches.isEmpty() && themes.isEmpty() && regions.size() < 2 && !simpleTopic(prompt, region) && !TRAVEL.matcher(prompt).find())
			return Optional.empty();
		var anchors = matches.stream().limit(4).toList();
		var ranked = new LinkedHashSet<>(anchors);
		for (var theme : themes) {
			if (ranked.stream().anyMatch(name -> theme.matches(name, categories.get(name)))) continue;
			ranked.add(choices.stream().filter(name -> theme.matches(name, categories.get(name))).findFirst().orElseThrow(() -> new Required(Issue.NO_MATCH, null)));
		}
		if (ranked.size() > 4) throw new Required(Issue.NO_MATCH, null);
		if (!themes.isEmpty()) {
			for (var place : choices) {
				if (ranked.size() >= 12) break;
				if (themes.stream().anyMatch(theme -> theme.matches(place, categories.get(place)))) ranked.add(place);
			}
		}
		ranked.addAll(choices);
		if (ranked.size() < 3 && themes.isEmpty()) return Optional.empty();
		// Keep all of a gallery city's existing photo choices available for manual swaps.
		var stops = new LinkedHashSet<>(ranked.stream().limit(12).toList());
		for (var photo : gallery.all()) {
			if (regions.contains(photo.city())) stops.add(photo.label());
		}
		categories.keySet().retainAll(stops);
		return Optional.of(new Destination(region, List.copyOf(stops), anchors, themes, Map.copyOf(categories)));
	}

	private List<String> names(CityPromotionCatalog.SearchHint area, Map<String, String> categories) {
		var labels = new LinkedHashSet<String>();
		var bundled = new HashMap<String, String>();
		for (var photo : gallery.all()) {
			if (photo.city().equals(area.area()))
				bundled.put(photo.label().split("\\(", 2)[0], photo.label());
		}
		for (var spot : catalog.localCandidates(area)) {
			var label = bundled.getOrDefault(spot.name(), spot.name());
			categories.putIfAbsent(label, spot.category());
			labels.add(label);
		}
		return List.copyOf(labels);
	}

	private static boolean simpleTopic(String prompt, String region) {
		return SIMPLE.matcher(prompt.replace(region, "")).replaceAll("").isBlank();
	}

	private List<String> named(String prompt, List<String> terms, CityPromotionCatalog.SearchHint hint, List<String> local) {
		var matches = LocalPlaceNames.mentioned(prompt, local, name -> hint.area());
		return matches.isEmpty() ? LocalPlaceNames.mentioned(prompt, catalog.localStreetNames(hint, terms), name -> hint.area()) : matches;
	}
}
