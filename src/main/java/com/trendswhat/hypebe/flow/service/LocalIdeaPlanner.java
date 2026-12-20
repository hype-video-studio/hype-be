package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import static com.trendswhat.hypebe.flow.service.FlowIdeas.*;

/** Three editorial treatments using stored tourism data, without AI requests or live travel claims. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalIdeaPlanner {
	private final LocalPlaces library;
	private final TravelDestinations destinations;

	LocalIdeaPlanner(LocalPlaces library, TravelDestinations destinations) {
		this.library = library;
		this.destinations = destinations;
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
	private static final Pattern FAMILY = Pattern.compile("아이와|아이가|아이들|어린이|가족");
	private static final Pattern LIGHT = Pattern.compile("야경|밤바다|노을|일몰|석양|일출(?!봉)|해돋이|해넘이");

	FlowIdeas plan(String prompt) {
		return plan(prompt, destinations.resolve(prompt).orElseThrow(TravelDestinations.Required::new));
	}

	Optional<FlowIdeas> tryPlan(String prompt) {
		// Opening an older saved project must not invalidate its existing cards.
		try {
			return Optional.of(plan(prompt));
		} catch (TravelDestinations.Required rejected) {
			return Optional.empty();
		}
	}

	private FlowIdeas plan(String prompt, TravelDestinations.Destination destination) {
		var region = destination.name();
		var titles = TITLES.getOrDefault(region, List.of(region + ", 한눈에 담기", region + ", 걸음의 속도로", region + ", 마지막 빛까지"));
		var stops = destination.stops();
		var anchors = destination.anchors();
		var themes = destination.themes();
		if (anchors.isEmpty() && themes.isEmpty()) {
			var focus = primaryStop(prompt, stops);
			if (focus != null) anchors = List.of(focus);
		}
		var light = LIGHT.matcher(prompt);
		var subject = light.find() ? light.group() : "";
		for (var theme : themes) {
			if (!subject.contains(theme.label)) subject = (subject + " " + theme.label).strip();
		}
		int preferred = NIGHT.matcher(prompt).find() ? 2 : WALK.matcher(prompt).find() ? 1 : 0;
		var photos = new LinkedHashMap<String, Long>();
		for (var place : stops) library.find(place).ifPresent(photo -> photos.put(place, photo.id()));
		var ideas = new ArrayList<Idea>();
		for (int kind = 0; kind < 3; kind++) {
			int style = (preferred + kind) % 3;
			var route = route(destination, style, anchors);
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
			var middle = route.get(route.size() / 2);
			var lines = switch (style) {
				case 0 -> List.of("어디서 본 듯한 이 빛", middle + " 너머로", "한눈에 담은 오늘");
				case 1 -> List.of("한 걸음 천천히", route.get(Math.min(2, route.size() - 1)) + " 곁에 잠시", "이 길을 기억해");
				default -> List.of("낮은 빛이 번지고", "머물던 마음도 흘러", last + "에 남은 우리");
			};
			var title = titles.get(style);
			if (!subject.isEmpty()) {
				title = switch (style) {
					case 0 -> region + " " + subject + ", 가까이서 본 장면들";
					case 1 -> region + " " + subject + " 산책";
					default -> region + " " + subject + ", 빛이 머무는 순간";
				};
			} else if (!anchors.isEmpty()) {
				title = switch (style) {
					case 0 -> first + ", 더 가까이";
					case 1 -> first + "에서 " + last + "까지";
					default -> last + "에 머문 빛";
				};
				if (title.length() > 100) title = titles.get(style);
			}
			var sequence = route.size() < 3 ? closeShots(route, style) : List.<Shot>of();
			var shots = sequence.isEmpty() && themes.size() == 1 ? streetScenes(route, themes, style) : Map.<String, Shot>of();
			if (!sequence.isEmpty()) hook = first + " · " + sequence.getFirst().scene();
			else if (shots.containsKey(first)) hook = shots.get(first).scene();
			ideas.add(new Idea(Kind.values()[kind], audience, title, hook, new Lyrics(title, MUSIC.get(style), lines),
					route, new Treatment(STYLES.get(style), TRANSITIONS.get(style), REASONS.get(style), stops, photos, false, shots, sequence)));
		}
		return new FlowIdeas(ideas);
	}

	private static String primaryStop(String prompt, List<String> stops) {
		var preference = FAMILY.matcher(prompt).find() ? "공원|박물관|미술관|과학관|체험|동물원|전시관"
				: prompt.matches(".*(초록|자연|캠핑).*") ? "숲|수목원|비자림|계림|공원" : "";
		if (preference.isEmpty()) return null;
		var filter = Pattern.compile(preference);
		return stops.stream().filter(stop -> filter.matcher(stop).find()).findFirst().orElse(null);
	}

	private static List<String> route(TravelDestinations.Destination destination, int style, List<String> anchors) {
		var places = destination.stops();
		var themes = destination.themes();
		var result = new LinkedHashSet<>(anchors);
		if (!themes.isEmpty()) {
			var related = new ArrayList<>(places.stream().filter(p -> themes.stream().anyMatch(t -> destination.matches(t, p))).toList());
			Collections.rotate(related, -style);
			for (var theme : themes) {
				if (result.stream().noneMatch(place -> destination.matches(theme, place)))
					result.add(related.stream().filter(place -> destination.matches(theme, place)).findFirst().orElseThrow());
			}
			// The resolver verifies a complete set of up to four stops in original ranking order.
			// Rotation may spread overlapping themes across too many places; keep that verified set.
			if (result.size() > 4) return places.stream().limit(4).toList();
			result.addAll(related);
			// With just one or two matches the storyboard uses different shots of the same places.
			return result.stream().limit(4).toList();
		}
		var ordered = new ArrayList<>(places);
		Collections.rotate(ordered, -(style * 4));
		result.addAll(ordered);
		return result.stream().limit(4).toList();
	}

	private static final List<String> FOOD_SCENES = List.of(
			"골목 입구에서 음식 이름이 적힌 간판을 찾아요.", "가게 앞에 줄지어 선 메뉴판을 눈높이에서 담아요.",
			"조리대 쪽으로 시선을 옮겨 손이 움직이는 순간을 잡아요.", "한 걸음 물러서서 식당들이 이어진 거리 전체를 보여 줘요.");
	private static final List<String> CAFE_SCENES = List.of(
			"거리 입구의 카페 간판으로 시작해요.", "창가 자리에 비치는 거리 풍경을 담아요.",
			"커피잔과 창틀이 겹치는 구도를 잡아요.", "카페 앞을 지나가는 발걸음에 시선을 맞춰요.");
	private static final List<String> STREET_MOTION = List.of(
			"가까운 부분부터 천천히 시야를 넓혀요.", "걸음에 맞춰 눈앞의 풍경을 옆으로 훑어요.",
			"시선을 한 지점에 두고 짧게 멈춰요.", "길이 끝나는 방향으로 천천히 멀어져요.");
	private static final List<String> DETAIL_SCENES = List.of(
			"장소를 알아볼 수 있는 특징 한 가지를 가까이 담아요.", "눈높이에서 풍경을 가로지르는 선을 따라가요.",
			"주변에서 빛이나 색이 달라지는 부분을 포착해요.", "멀리 물러나 전체 풍경을 보여 줘요.");

	private static List<Shot> closeShots(List<String> route, int style) {
		var sequence = new ArrayList<Shot>();
		for (int i = 0; i < 4; i++) {
			var place = route.get(i * route.size() / 4);
			var lines = TravelTheme.FOOD.matches(place) ? FOOD_SCENES : TravelTheme.CAFE.matches(place) ? CAFE_SCENES : DETAIL_SCENES;
			int index = (style + i) % 4;
			sequence.add(new Shot(lines.get(index), STREET_MOTION.get(index)));
		}
		return sequence;
	}

	private static Map<String, Shot> streetScenes(List<String> route, List<TravelTheme> themes, int style) {
		if (!themes.contains(TravelTheme.FOOD) && !themes.contains(TravelTheme.CAFE)) return Map.of();
		var shots = new LinkedHashMap<String, Shot>();
		for (var place : route) {
			var lines = TravelTheme.FOOD.matches(place) ? FOOD_SCENES : TravelTheme.CAFE.matches(place) ? CAFE_SCENES : null;
			if (lines == null) continue;
			int index = (style + shots.size()) % lines.size();
			shots.put(place, new Shot(place + " · " + lines.get(index), STREET_MOTION.get(index)));
		}
		return shots;
	}

}
