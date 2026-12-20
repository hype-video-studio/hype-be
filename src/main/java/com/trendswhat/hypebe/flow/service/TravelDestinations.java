package com.trendswhat.hypebe.flow.service;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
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

	record Destination(String name, List<String> stops, List<String> anchors) {}
	public static final class Required extends RuntimeException {}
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
		var terms = LocalPlaceNames.terms(prompt);
		var matches = LocalPlaceNames.mentioned(prompt, gallery.all().stream().map(LocalPlaces.Place::label).toList(),
				name -> gallery.find(name).orElseThrow().city());
		var namedCities = matches.stream().flatMap(name -> gallery.find(name).stream()).map(LocalPlaces.Place::city).toList();
		var regions = gallery.all().stream().map(LocalPlaces.Place::city).distinct()
				.filter(city -> terms.contains(city) || namedCities.contains(city))
				.sorted(Comparator.comparingInt(city -> terms.contains(city) ? terms.indexOf(city) : Integer.MAX_VALUE)).toList();
		var choices = new LinkedHashSet<String>();
		String region;
		if (!regions.isEmpty()) {
			region = String.join(" · ", regions);
			// A gallery city can have other named landmarks in the tourism directory.
			// Keep the actual named stop when no bundled photo covers it.
			if (regions.size() == 1 && matches.isEmpty() && !simpleTopic(TRAVEL.matcher(prompt).replaceAll(""), region)) {
				matches = catalog.localHint(region).map(hint -> named(prompt, terms, hint, catalog.localCandidates(hint))).orElseGet(List::of);
				choices.addAll(matches.stream().limit(4).toList());
			}
			for (int i = 0; i < 12; i++) {
				for (String city : regions) {
					var cityStops = gallery.all().stream().filter(p -> p.city().equals(city)).toList();
					if (i < cityStops.size()) choices.add(cityStops.get(i).label());
				}
			}
		} else {
			var hint = catalog.localHint(prompt);
			if (hint.isEmpty()) return Optional.empty();
			region = hint.get().area();
			var local = catalog.localCandidates(hint.get());
			matches = named(prompt, terms, hint.get(), local);
			choices.addAll(matches.stream().limit(4).toList());
			choices.addAll(local.stream().filter(place -> !choices.contains(place)).limit(12 - choices.size()).toList());
		}
		if (choices.size() < 3) return Optional.empty();
		if (matches.isEmpty() && regions.size() < 2 && !simpleTopic(prompt, region) && !TRAVEL.matcher(prompt).find())
			return Optional.empty();
		return Optional.of(new Destination(region, List.copyOf(choices), matches.stream().limit(4).toList()));
	}

	private static boolean simpleTopic(String prompt, String region) {
		return SIMPLE.matcher(prompt.replace(region, "")).replaceAll("").isBlank();
	}

	private List<String> named(String prompt, List<String> terms, CityPromotionCatalog.SearchHint hint, List<String> local) {
		var matches = LocalPlaceNames.mentioned(prompt, local, name -> hint.area());
		return matches.isEmpty() ? LocalPlaceNames.mentioned(prompt, catalog.localStreetNames(hint, terms), name -> hint.area()) : matches;
	}
}
