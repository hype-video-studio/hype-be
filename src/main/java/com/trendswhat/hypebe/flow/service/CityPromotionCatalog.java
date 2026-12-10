package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class CityPromotionCatalog {
	private static final Pattern GYEONGJU_OVERVIEW = Pattern.compile(
			"^(?:경상북도\\s*)?경주(?:시)?(?:를|을|의)?\\s*(?:전체(?:적(?:인|으로))?\\s*)?"
				+ "(?:관광\\s*|여행\\s*)?(?:홍보(?:하는)?|소개(?:하는)?|여행|관광)\\s*영상(?:을|이)?"
				+ "(?:\\s*(?:만들어\\s*줘|만들어\\s*주세요|만들고\\s*싶어|부탁해|추천해\\s*줘))?[.!?\\s]*$");
	private static final List<Route> GYEONGJU_ROUTES = List.of(
			new Route("경주 신라 왕경", "경주, 신라의 왕경을 한 바퀴",
					List.of(1492402L, 126207L, 128526L, 2603509L), "서정적 포크 · 미디엄 템포",
					List.of("대릉원 능선 너머 아침이 번져", "첨성대 아래 시간이 흐르고 월지에 불빛이 내려", "월정교를 건너 다시 경주로")),
			new Route("경주 세계유산", "경주, 세계유산에서 박물관까지",
					List.of(126166L, 126216L, 129778L), "시네마틱 어쿠스틱 · 느린 템포",
					List.of("불국사 돌계단을 따라 걷는 길", "석굴암을 지나 신라의 흔적을 만나", "박물관에 남은 이야기가 경주를 부르네")),
			new Route("경주 마을과 호수", "경주, 골목과 호수 사이",
					List.of(2658227L, 127855L, 126134L), "인디 팝 · 미디엄 템포",
					List.of("황리단길 골목마다 발걸음이 모여", "양동마을 지붕 위로 바람이 불고", "보문호 물결 끝에 경주가 남아")));
	private static final List<Long> GYEONGJU_IDS = GYEONGJU_ROUTES.stream().flatMap(route -> route.ids().stream()).distinct().toList();
	private final JdbcClient db;

	CityPromotionCatalog(JdbcClient db) {
		this.db = db;
	}

	public record Place(long id, String name) {
		String label() {
			return name.replaceFirst("^경주\\s+", "").replaceFirst("\\s*\\[.*]$", "");
		}
	}

	private record Route(String topic, String title, List<Long> ids, String genre, List<String> lyrics) {
		List<Place> places(Map<Long, Place> places) {
			return ids.stream().map(places::get).toList();
		}
	}

	public Optional<List<Place>> placesFor(String prompt, String kind) {
		return loadPlaces(prompt).map(places -> {
			int index = switch (kind) {
				case "kind2" -> 1;
				case "kind3" -> 2;
				default -> 0;
			};
			return GYEONGJU_ROUTES.get(index).places(places);
		});
	}

	Optional<FlowIdeas> ideasFor(String prompt) {
		return loadPlaces(prompt).map(places -> {
			var ideas = new ArrayList<FlowIdeas.Idea>();
			for (int index = 0; index < GYEONGJU_ROUTES.size(); index++) {
				var route = GYEONGJU_ROUTES.get(index);
				var itinerary = route.places(places).stream().map(Place::label).collect(Collectors.joining(" → "));
				ideas.add(new FlowIdeas.Idea(FlowIdeas.Kind.values()[index], route.topic(), route.title(),
						itinerary, new FlowIdeas.Lyrics(route.title(), route.genre(), route.lyrics())));
			}
			return new FlowIdeas(ideas);
		});
	}

	static boolean isGyeongjuOverview(String prompt) {
		return GYEONGJU_OVERVIEW.matcher(prompt.strip()).matches();
	}

	private Optional<Map<Long, Place>> loadPlaces(String prompt) {
		if (!isGyeongjuOverview(prompt)) return Optional.empty();
		var places = db.sql("""
				SELECT content_id, title FROM tourism_places
				WHERE content_id IN (:ids) AND address LIKE '%경주시%' AND image_license = 'Type1'
				""").param("ids", GYEONGJU_IDS)
				.query((row, index) -> new Place(row.getLong("content_id"), row.getString("title"))).list()
				.stream().collect(Collectors.toMap(Place::id, Function.identity()));
		return places.keySet().containsAll(GYEONGJU_IDS) ? Optional.of(places) : Optional.empty();
	}
}
