package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import static com.trendswhat.hypebe.flow.service.FlowIdeas.*;

/** Three editorial treatments using stored tourism data, without AI requests or live travel claims. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalIdeaPlanner {
	private final LocalPlaces library;
	private final CityPromotionCatalog catalog;

	LocalIdeaPlanner(LocalPlaces library, CityPromotionCatalog catalog) {
		this.library = library;
		this.catalog = catalog;
	}

	private static final Map<String, List<String>> TITLES = Map.of(
			"부산", List.of("파도를 따라, 해운대", "언덕에서 항구까지", "다리를 건너는 불빛"),
			"경주", List.of("바다에서 돌의 도시로", "돌담 안쪽의 산책", "물에 담은 신라의 밤"),
			"서울", List.of("문을 열면 또 다른 서울", "골목으로 한 걸음 더", "강에서 산까지, 빛을 잇다"),
			"제주", List.of("섬의 동쪽은 무슨 색일까", "숲과 돌 사이로", "물이 바다에 닿을 때"),
			"강릉", List.of("파도 끝의 커피 한 잔", "처마 너머 호수", "기찻길이 바다에 닿으면"),
			"전주", List.of("지붕과 지붕 사이", "손끝으로 기억하는 전주", "초록에서 물빛으로"));
	private static final List<String> STYLES = List.of("풍경의 크기", "걷는 사람의 시선", "빛과 여운");
	private static final List<String> TRANSITIONS = List.of(
			"가까운 질감에서 넓은 전경으로, 크기가 달라질 때 컷을 바꿔요.",
			"다음 장면에도 같은 방향의 선을 찾아 걷는 리듬을 이어요.",
			"밝은 면에서 그림자로 천천히 옮겨 가고 마지막 풍경에 오래 머물러요.");
	private static final List<String> REASONS = List.of(
			"첫 장면에 질문을 던지고 마지막에 전체 풍경을 보여 주는 구성입니다.",
			"관광지의 이름보다 한 걸음씩 달라지는 시선에 집중합니다.",
			"설명을 줄이고 색과 음악이 남는 엔딩을 만듭니다.");
	private static final List<String> MUSIC = List.of("경쾌한 어쿠스틱", "가벼운 리듬", "느린 피아노");
	private static final Pattern NIGHT = Pattern.compile("밤|노을|야경|감성|잔잔|석양|일몰|해질");
	private static final Pattern WALK = Pattern.compile("걷|산책|골목|도보|역사|문화|가족|아이|친구|시장");
	private static final Pattern TRAIN = Pattern.compile("기차|철도|열차|KTX|케이티엑스");
	private static final Pattern CAFE = Pattern.compile("카페|커피");
	private static final Pattern FAMILY = Pattern.compile("아이와|아이가|아이들|어린이|가족");
	private static final Pattern SEASIDE = Pattern.compile("바다|파도|해변|해안|해수욕장");
	private static final Pattern WATER = Pattern.compile("바다|해변|해수욕장|바위|해안|등대|해변|전망대|항$|포$|폭포|수변|동백섬");

	FlowIdeas plan(String prompt) {
		var compact = prompt.replaceAll("\\s+", "");
		var matches = LocalPlaceNames.mentioned(prompt, library.all().stream().map(LocalPlaces.Place::label).toList(),
				name -> library.find(name).orElseThrow().city());
		var namedCities = matches.stream().flatMap(name -> library.find(name).stream()).map(LocalPlaces.Place::city).toList();
		var regions = library.all().stream().map(LocalPlaces.Place::city).distinct()
				.filter(city -> compact.contains(city) || namedCities.contains(city))
				.sorted(Comparator.comparingInt(city -> compact.contains(city) ? compact.indexOf(city) : Integer.MAX_VALUE)).toList();
		var choices = new LinkedHashSet<String>();
		var titles = List.<String>of();
		String region;
		if (!regions.isEmpty()) {
			region = String.join(" · ", regions);
			for (int i = 0; i < 12; i++) {
				for (String city : regions) {
					var cityStops = library.all().stream().filter(p -> p.city().equals(city)).toList();
					if (i < cityStops.size()) choices.add(cityStops.get(i).label());
				}
			}
			if (regions.size() == 1) titles = TITLES.getOrDefault(region, List.of());
		} else {
			var hint = catalog.localHint(prompt);
			region = hint.map(h -> h.area()).orElse("");
			if (hint.isPresent()) {
				var local = catalog.localCandidates(hint.get());
				matches = LocalPlaceNames.mentioned(prompt, local, name -> hint.get().area());
				choices.addAll(matches.stream().limit(4).toList());
				choices.addAll(local.stream().filter(place -> !choices.contains(place)).limit(12 - choices.size()).toList());
			}
		}
		boolean generic = choices.size() < 4;
		if (generic) {
			region = shortSubject(prompt);
			choices.clear();
			choices.addAll(List.of("첫인상", "가까이 본 풍경", "멀리서 본 풍경", "기억하고 싶은 순간", "출발하는 길", "첫 번째 정거장",
					"발길이 머문 곳", "돌아오는 길", "아침의 색", "한낮의 빛", "해 질 무렵", "마지막 불빛"));
		}
		if (titles.isEmpty()) titles = List.of(region + ", 한눈에 담기", region + ", 걸음의 속도로", region + ", 마지막 빛까지");
		var stops = List.copyOf(choices);
		var anchors = matches.stream().filter(choices::contains).limit(4).toList();
		if (anchors.isEmpty()) {
			var focus = primaryStop(prompt, stops);
			if (focus != null) anchors = List.of(focus);
		}
		int preferred = NIGHT.matcher(prompt).find() ? 2 : WALK.matcher(prompt).find() ? 1 : 0;
		var photos = new LinkedHashMap<String, Long>();
		for (var place : stops) library.find(place).ifPresent(photo -> photos.put(place, photo.id()));
		var ideas = new ArrayList<Idea>();
		for (int kind = 0; kind < 3; kind++) {
			int style = (preferred + kind) % 3;
			var route = route(stops, style, anchors, SEASIDE.matcher(prompt).find());
			var first = route.getFirst();
			var last = route.getLast();
			var audience = switch (style) {
				case 0 -> "첫 여행을 계획하는 사람";
				case 1 -> prompt.matches(".*(아이|가족).*") ? "가족과 천천히 걷는 여행자" : "골목과 일상을 좋아하는 여행자";
				default -> prompt.contains("커플") ? "둘만의 시간을 남기려는 커플" : "사진과 음악을 좋아하는 사람";
			};
			var hook = switch (style) {
				case 0 -> "“여기, 어디일까요?” " + first + "의 한 부분으로 시작해요.";
				case 1 -> first + "에서 먼저 눈에 들어온 선을 따라가요.";
				default -> first + "의 가장 밝은 부분만 남기고 소리를 낮춰요.";
			};
			var lines = switch (style) {
				case 0 -> List.of("어디서 본 듯한 이 빛", route.get(1) + " 너머로", "한눈에 담은 오늘");
				case 1 -> List.of("한 걸음 천천히", route.get(2) + " 곁에 잠시", "이 길을 기억해");
				default -> List.of("낮은 빛이 번지고", "머물던 마음도 흘러", last + "에 남은 우리");
			};
			var title = titles.get(style);
			if ((!anchors.isEmpty() || SEASIDE.matcher(prompt).find()) && !generic) {
				title = switch (style) {
					case 0 -> first + ", 더 가까이";
					case 1 -> first + "에서 " + last + "까지";
					default -> last + "에 머문 빛";
				};
				if (title.length() > 100) title = titles.get(style);
			}
			ideas.add(new Idea(Kind.values()[kind], audience, title, hook, new Lyrics(title, MUSIC.get(style), lines),
					route, new Treatment(STYLES.get(style), TRANSITIONS.get(style), REASONS.get(style), stops, photos, generic)));
		}
		return new FlowIdeas(ideas);
	}

	private static String primaryStop(String prompt, List<String> stops) {
		var preference = TRAIN.matcher(prompt).find() ? "역$|철도|레일|블루라인파크"
				: CAFE.matcher(prompt).find() ? "커피|카페"
				: FAMILY.matcher(prompt).find() ? "공원|박물관|미술관|과학관|체험|동물원|전시관"
				: prompt.matches(".*(숲|수목|초록|자연).*") ? "숲|수목원|비자림|계림|공원"
				: prompt.matches(".*(시장|음식|맛집|먹거리).*") ? "시장|먹거리|음식"
				: prompt.matches(".*(절에|절을|사찰|불교).*") ? "사$|암$|절$" : "";
		if (preference.isEmpty()) return null;
		var filter = Pattern.compile(preference);
		return stops.stream().filter(stop -> filter.matcher(stop).find()).findFirst().orElse(null);
	}

	private static List<String> route(List<String> places, int style, List<String> anchors, boolean sea) {
		int offset = style * 4 % places.size();
		var ordered = IntStream.range(0, places.size()).mapToObj(i -> places.get((offset + i) % places.size()));
		if (sea) ordered = ordered.sorted(Comparator.comparing(p -> !WATER.matcher(p).find()));
		var result = new LinkedHashSet<>(anchors);
		ordered.forEach(result::add);
		return result.stream().limit(4).toList();
	}

	private static String shortSubject(String prompt) {
		var subject = prompt.replaceAll("30\\s*초|홍보\\s*영상|여행\\s*영상|만들어\\s*(줘|주세요)", " ")
				.replaceAll("\\s+", " ").strip();
		if (subject.isBlank()) return "나의 여행";
		return subject.substring(0, subject.offsetByCodePoints(0, Math.min(20, subject.codePointCount(0, subject.length()))));
	}
}
