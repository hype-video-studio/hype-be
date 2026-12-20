package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalIdeaPlannerTest {
	private final LocalPlaces places = new LocalPlaces();
	private final LocalIdeaPlanner planner = new LocalIdeaPlanner(places, new TravelDestinations(places, mock(CityPromotionCatalog.class)));

	LocalIdeaPlannerTest() throws IOException {}

	private static List<CityPromotionCatalog.Candidate> directory(List<String> names) {
		return names.stream().map(name -> new CityPromotionCatalog.Candidate(name, "")).toList();
	}

	@Test void neverTurnsBusinessSearchesOrUnavailableThemesIntoAnOrdinaryCityTour() {
		for (var prompt : List.of("서울 맛집", "경복궁 주변 맛집", "부산맛집 추천", "서울 여행 브런치 맛 집", "해운대 횟집 투어",
				"전주 한옥마을 식당 순위", "경주 여행 카페 추천", "부산 여행 숙소 예약", "제주 호텔 비교", "서울 쇼핑몰 투어",
				"서울 바다", "전주 기차여행", "서울 폭포와 박물관", "경주 월정교에서 시작하는 바다와 카페거리 여행")) {
			assertThrows(TravelDestinations.Required.class, () -> planner.plan(prompt), prompt);
			assertTrue(planner.tryPlan(prompt).isEmpty(), prompt);
		}
	}

	@Test void searchesTheRegionalCatalogBeforeCuttingTheListDownToTwelvePlaces() {
		var catalog = mock(CityPromotionCatalog.class);
		var seoul = new CityPromotionCatalog.SearchHint("서울", List.of(), "11", "");
		when(catalog.localHint("서울")).thenReturn(java.util.Optional.of(seoul));
		var food = List.of("장충동 족발 골목", "서울 삼각지 대구탕 골목", "서울 동대문 닭한마리 골목", "세종마을 음식문화거리", "왕십리맛골목");
		var candidates = new java.util.ArrayList<>(List.of("문구완구시장", "역사문화공원", "서울숲", "서울광장", "명동성당",
				"도서관", "전망대", "왕궁", "기차역", "강변공원", "동물원", "도심 미술관", "상수동 카페거리", "성수동 카페거리"));
		candidates.addAll(food);
		when(catalog.localCandidates(seoul)).thenReturn(directory(candidates));
		var destinations = new TravelDestinations(places, catalog);
		var local = new LocalIdeaPlanner(places, destinations);
		var rejected = assertThrows(TravelDestinations.Required.class, () -> destinations.require("서울 맛집"));
		assertEquals(TravelDestinations.Issue.DINING, rejected.issue);
		assertEquals("서울 먹거리 골목", rejected.suggestion);
		assertEquals("서울 카페거리", assertThrows(TravelDestinations.Required.class, () -> destinations.require("서울 카페 추천")).suggestion);
		assertDoesNotThrow(() -> destinations.require(rejected.suggestion));
		assertThrows(TravelDestinations.Required.class, () -> destinations.brief("서울 맛집"));
		var plans = local.plan("서울 먹거리 골목").ideas();
		assertEquals(3, plans.stream().map(FlowIdeas.Idea::itinerary).distinct().count());
		for (var plan : plans) {
			assertTrue(plan.title().contains("먹거리"));
			assertTrue(food.containsAll(plan.itinerary()), plan.itinerary().toString());
			assertEquals(4, plan.itinerary().stream().distinct().count());
			assertTrue(plan.treatment().choices().containsAll(plan.itinerary()));
			assertTrue(plan.itinerary().stream().noneMatch(plan.treatment().photos()::containsKey));
			assertTrue(plan.itinerary().stream().allMatch(plan.treatment().shots()::containsKey));
		}
		for (var plan : local.plan("서울 카페거리").ideas()) {
			assertEquals(2, plan.itinerary().size());
			assertEquals(4, plan.treatment().sequence().size());
			assertTrue(plan.itinerary().containsAll(List.of("상수동 카페거리", "성수동 카페거리")));
			assertTrue(plan.itinerary().getFirst().contains("카페거리"));
		}
	}

	@Test void keepsEveryRequestedThemeAndNamedStopInEveryTreatment() {
		for (var card : planner.plan("서울 경복궁과 한옥 산책").ideas()) {
			assertEquals("경복궁", card.itinerary().getFirst());
			assertTrue(card.itinerary().stream().anyMatch(name -> name.contains("한옥")));
		}
		for (var card : planner.plan("강릉 기차여행과 카페거리").ideas()) {
			assertTrue(card.itinerary().containsAll(List.of("정동진역", "강릉커피거리")));
		}
		for (var card : planner.plan("서울 야경").ideas()) assertTrue(card.title().contains("야경"));
		for (var card : planner.plan("강릉 안목해변, 파도 앞 커피 한 잔").ideas())
			assertTrue(card.itinerary().containsAll(List.of("안목해변", "강릉커피거리")));
		for (var card : planner.plan("서울 맛집 말고 경복궁 야경").ideas())
			assertEquals("경복궁", card.itinerary().getFirst());
		for (var card : planner.plan("경주, 바다에서 월정교까지").ideas())
			assertTrue(card.itinerary().containsAll(List.of("월정교", "경주 문무대왕릉")));
	}

	@Test void doesNotConfuseNamesThatShareOnlyASuffixOrAWord() {
		var catalog = mock(CityPromotionCatalog.class);
		var seoul = new CityPromotionCatalog.SearchHint("서울", List.of(), "11", "");
		when(catalog.localHint("서울")).thenReturn(java.util.Optional.of(seoul));
		when(catalog.localCandidates(seoul)).thenReturn(List.of(
				new CityPromotionCatalog.Candidate("삼성해맞이공원", "NA040100"),
				new CityPromotionCatalog.Candidate("신선경과 류인호 묘역", "HS010800"),
				new CityPromotionCatalog.Candidate("폭포책방 아름인도서관", "VE090300"),
				new CityPromotionCatalog.Candidate("화랑대 철도공원", "VE030100"),
				new CityPromotionCatalog.Candidate("홍제천인공폭포", "NA050100")));
		var local = new LocalIdeaPlanner(places, new TravelDestinations(places, catalog));
		assertThrows(TravelDestinations.Required.class, () -> local.plan("서울 해변"));
		for (var plan : local.plan("서울 기차여행").ideas()) assertEquals(List.of("화랑대 철도공원"), plan.itinerary());
		for (var plan : local.plan("서울 폭포").ideas()) assertEquals(List.of("홍제천인공폭포"), plan.itinerary());
	}

	@Test void requiresADestinationRatherThanFillingAnUnrelatedTopicWithGenericScenes() {
		for (var topic : List.of("주말에 집에서 화분을 돌보는 조용한 아침", "비 오는 날 집에서 즐기는 따뜻한 차 한 잔",
				"내 반려견의 하루", "서울에서 집에서 화분을 돌보는 아침", "자동차 경주", "경주마 훈련",
				"자동차 경주 홍보 영상", "서울 주식시장 분석", "부산 부동산 시장 전망", "제주 감귤로 만드는 차",
				"전주곡 연주", "서울우유 만들기", "부산물 처리", "모르는 경우도 있어", "안목을 높이는 방법",
				"아무 여행 영상", "여행지 추천", "가족과 산책", "주말 여행", "가".repeat(2000))) {
			assertThrows(TravelDestinations.Required.class, () -> planner.plan(topic), topic);
		}
	}

	@Test void acceptsNamedDestinationsIncludingGalleryAliasesAndMixedThemes() {
		for (var input : List.of("경주, 바다에서 월정교까지", "강릉 안목해변, 파도 앞 커피 한 잔", "부산 흰여울길의 오후",
				"제주 성산일출봉의 첫 햇살", "전주 한옥마을, 처마 아래 하룻밤", "경주여행", "서울 야경",
				"제주도", "광안리에서", "부산광역시 관광", "월정교", "해운대", "첨성대", "경복궁",
				"제주도에서 2박 3일", "부산에서 1박 2일", "서울 3일 일정", "경주로 떠나요", "강릉에서 보내는 하루",
				"제주 서핑", "제주도에서 캠핑", "경주 홍보 영상")) {
			var ideas = planner.plan(input);
			assertEquals(3, ideas.ideas().size(), input);
			assertTrue(ideas.ideas().stream().noneMatch(i -> i.treatment().placeholders()), input);
		}
	}

	@Test void storedDirectionRemainsReadableAndNewTravelChoicesDoNotUseGenericShots() {
		var mapper = new ObjectMapper();
		var shots = java.util.Map.of("찻잎", new FlowIdeas.Shot("찻잎을 덜어요.", "가까이 다가가요."));
		var previous = new FlowIdeas.Treatment("기존 기획", "전환", "이유", List.of("찻잎"), java.util.Map.of(), true, shots);
		assertEquals(previous, mapper.readValue(mapper.writeValueAsString(previous), FlowIdeas.Treatment.class));
		var travel = planner.plan("강릉 안목해변에서 커피 한 잔");
		var json = mapper.writeValueAsString(travel);
		assertFalse(json.contains("\"shots\""));
		assertTrue(travel.ideas().stream().allMatch(card -> card.treatment().photos().containsKey("안목해변")));
		assertEquals(travel, mapper.readValue(json, FlowIdeas.class));
	}

	@Test void galleryHasNoMissingPlaceOrPhoto() throws IOException {
		for (var place : places.all()) {
			assertTrue(place.source().startsWith("https://tong.visitkorea.or.kr/cms/"));
			try (var input = place.resource().getInputStream()) {
				var image = javax.imageio.ImageIO.read(input);
				assertNotNull(image);
				assertTrue(image.getWidth() > 240 && image.getHeight() > 240);
			}
			assertEquals(place, places.find(place.label()).orElseThrow());
		}
	}

	@Test void sixDestinationsHaveDistinctVisualRoutesAndOpeningShots() {
		for (var city : List.of("부산", "경주", "서울", "강릉", "전주", "제주")) {
			var ideas = planner.plan(city + " 30초 관광 홍보 영상").ideas();
			assertEquals(12, ideas.stream().flatMap(i -> i.itinerary().stream()).distinct().count(), city);
			assertEquals(3, ideas.stream().map(FlowIdeas.Idea::hook).distinct().count());
			for (var idea : ideas) {
				assertEquals(12, idea.treatment().photos().size());
				assertTrue(idea.itinerary().stream().allMatch(idea.treatment().photos()::containsKey));
				assertFalse(idea.treatment().placeholders());
			}
		}
	}

	@Test void specificPlaceAndMoodSurvivePlanning() {
		var night = planner.plan("야경을 담은 부산 광안리 쇼츠").ideas();
		assertEquals("빛과 여운", night.getFirst().treatment().style());
		assertTrue(night.stream().allMatch(idea -> idea.itinerary().getFirst().equals("광안리해수욕장")));
		var train = planner.plan("강릉 기차여행").ideas();
		assertEquals("정동진역", train.getFirst().itinerary().getFirst());
		var heritage = planner.plan("첨성대와 함께 역사 산책").ideas();
		assertEquals("경주 첨성대", heritage.getFirst().itinerary().getFirst());
		assertEquals("걷는 사람의 시선", heritage.getFirst().treatment().style());

	}

	@Test void followsOrderedNamesAndIgnoresContainedMatches() {
		for (var idea : planner.plan("부산 광안리에서 해운대로 가는 길").ideas())
			assertEquals(List.of("광안리해수욕장", "해운대해수욕장"), idea.itinerary().subList(0, 2));
		for (var idea : planner.plan("서울 DDP에서 북촌과 경복궁으로").ideas())
			assertEquals(List.of("동대문디자인플라자(DDP)", "북촌한옥마을 감고당길", "경복궁"), idea.itinerary().subList(0, 3));
		var line = planner.plan("해운대 블루라인파크에서 경주 월정교까지").ideas().getFirst();
		assertEquals(List.of("해운대 블루라인파크", "월정교"), line.itinerary().subList(0, 2));
		var beach = planner.plan("강릉 안목해변에서 경포대로").ideas().getFirst();
		assertEquals(List.of("안목해변", "강릉 경포대"), beach.itinerary().subList(0, 2));
		assertEquals("우도", planner.plan("제주 우도 여행").ideas().getFirst().itinerary().getFirst());
	}

	@Test void looksUpNamedLandmarksMissingFromAGalleryCityWithoutInventingAPhoto() {
		var city = mock(CityPromotionCatalog.class);
		var hint = new CityPromotionCatalog.SearchHint("경주", List.of(), "47", "경주시");
		when(city.localHint("경주")).thenReturn(java.util.Optional.of(hint));
		when(city.localCandidates(hint)).thenReturn(directory(List.of("경주 황리단길", "경주 대릉원 일원")));
		var planner = new LocalIdeaPlanner(places, new TravelDestinations(places, city));
		for (var idea : planner.plan("경주 황리단길").ideas()) {
			assertEquals("경주 황리단길", idea.itinerary().getFirst());
			assertTrue(idea.treatment().choices().containsAll(idea.itinerary()));
			assertFalse(idea.treatment().photos().containsKey("경주 황리단길"));
			assertTrue(idea.treatment().photos().containsKey("월정교"));
		}
	}

	@Test void recognizesParkAndStreetNamesWhenTheDirectoryUsesLongerNames() {
		var parks = List.of("설악산국립공원", "설악산 국립공원", "설악산 권금성");
		assertEquals(List.of("설악산국립공원"), LocalPlaceNames.mentioned("가을 설악산 등산", parks, name -> "강원"));
		var streets = List.of("대구 동성로거리", "대구 근대골목");
		assertEquals(List.of("대구 동성로거리"), LocalPlaceNames.mentioned("대구 동성로", streets, name -> "대구"));
		assertTrue(LocalPlaceNames.mentioned("대구 경기 결과", streets, name -> "대구").isEmpty());
	}

	@Test void prioritizesNamedPlacesOutsideTheGalleryBeforeReducingTheChoices() {
		var city = mock(CityPromotionCatalog.class);
		var hint = new CityPromotionCatalog.SearchHint("포항", List.of(), "37", "포항시");
		when(city.localHint(anyString())).thenReturn(java.util.Optional.of(hint));
		when(city.localCandidates(hint)).thenReturn(directory(List.of("가", "나", "다", "라", "마", "바", "사",
				"아", "자", "차", "카", "타", "영일대해수욕장", "호미곶 해맞이광장", "호미곶 등대")));
		var idea = new LocalIdeaPlanner(places, new TravelDestinations(places, city)).plan("포항 호미곶과 영일대").ideas().getFirst();
		assertEquals(List.of("호미곶 해맞이광장", "영일대해수욕장"), idea.itinerary().subList(0, 2));
		assertEquals(12, idea.treatment().choices().size());
		assertTrue(idea.treatment().photos().isEmpty());
	}
}
