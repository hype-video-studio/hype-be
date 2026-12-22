package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;

import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.LocalPlaceNames;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TravelEvidenceTest {
	private final LocalPlaces places = new LocalPlaces();
	private final TravelDestinations destinations = new TravelDestinations(places, mock(CityPromotionCatalog.class));

	private OpenAiIdeaPlanner.Evidence evidence(String text) { return evidence(destinations, text); }

	private static OpenAiIdeaPlanner.Evidence evidence(TravelDestinations resolver, String text) {
		return OpenAiIdeaPlanner.evidence(resolver.resolve(text).orElseThrow(TravelDestination.Required::new), text);
	}

	private List<String> names(String text) { return evidence(text).travel().candidates(); }

	TravelEvidenceTest() throws IOException {}

	private static List<CityPromotionCatalog.Candidate> directory(List<String> names) {
		return names.stream().map(name -> new CityPromotionCatalog.Candidate(name, "")).toList();
	}

	@Test void neverTurnsBusinessSearchesOrUnavailableThemesIntoAnOrdinaryCityTour() {
		for (var prompt : List.of("서울 맛집", "경복궁 주변 맛집", "부산맛집 추천", "서울 여행 브런치 맛 집", "해운대 횟집 투어",
				"전주 한옥마을 식당 순위", "경주 여행 카페 추천", "부산 여행 숙소 예약", "제주 호텔 비교", "서울 쇼핑몰 투어",
				"서울 바다", "전주 기차여행", "서울 폭포와 박물관", "경주 월정교에서 시작하는 바다와 카페거리 여행")) {
			assertThrows(TravelDestination.Required.class, () -> evidence(prompt), prompt);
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
		var rejected = assertThrows(TravelDestination.Required.class, () -> destinations.require("서울 맛집"));
		assertEquals(TravelDestination.Issue.DINING, rejected.issue);
		assertEquals("서울 먹거리 골목", rejected.suggestion);
		assertEquals("서울 카페거리", assertThrows(TravelDestination.Required.class, () -> destinations.require("서울 카페 추천")).suggestion);
		assertDoesNotThrow(() -> destinations.require(rejected.suggestion));
		assertThrows(TravelDestination.Required.class, () -> destinations.brief("서울 맛집"));
		var candidatesForFood = evidence(destinations, "서울 먹거리 골목");
		assertTrue(food.containsAll(candidatesForFood.travel().candidates()));
		assertEquals(4, candidatesForFood.placesPerFilm());
		var cafe = evidence(destinations, "서울 카페거리");
		assertEquals(2, cafe.placesPerFilm());
		assertTrue(cafe.travel().candidates().containsAll(List.of("상수동 카페거리", "성수동 카페거리")));
	}

	@Test void keepsNamedStopsAndAllThemeConstraintsInTheApiEvidence() {
		var palace = evidence("서울 경복궁과 한옥 산책");
		assertEquals(List.of("경복궁"), palace.travel().landmarks());
		assertTrue(palace.travel().candidates().stream().anyMatch(name -> name.contains("한옥")));
		assertTrue(names("강릉 기차여행과 카페거리").containsAll(List.of("정동진역", "강릉커피거리")));
		assertTrue(names("강릉 안목해변, 파도 앞 커피 한 잔").containsAll(List.of("안목해변", "강릉커피거리")));
		assertEquals("경복궁", names("서울 맛집 말고 경복궁 야경").getFirst());
		assertTrue(names("경주, 바다에서 월정교까지").containsAll(List.of("월정교", "경주 문무대왕릉")));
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
		var local = new TravelDestinations(places, catalog);
		assertThrows(TravelDestination.Required.class, () -> evidence(local, "서울 해변"));
		assertEquals(List.of("화랑대 철도공원"), evidence(local, "서울 기차여행").travel().candidates());
		assertEquals(List.of("홍제천인공폭포"), evidence(local, "서울 폭포").travel().candidates());
	}

	@Test void requiresADestinationRatherThanFillingAnUnrelatedTopicWithGenericScenes() {
		for (var topic : List.of("주말에 집에서 화분을 돌보는 조용한 아침", "비 오는 날 집에서 즐기는 따뜻한 차 한 잔",
				"내 반려견의 하루", "서울에서 집에서 화분을 돌보는 아침", "자동차 경주", "경주마 훈련",
				"자동차 경주 홍보 영상", "서울 주식시장 분석", "부산 부동산 시장 전망", "제주 감귤로 만드는 차",
				"전주곡 연주", "서울우유 만들기", "부산물 처리", "모르는 경우도 있어", "안목을 높이는 방법",
				"아무 여행 영상", "여행지 추천", "가족과 산책", "주말 여행", "가".repeat(2000))) {
			assertThrows(TravelDestination.Required.class, () -> evidence(topic), topic);
		}
	}

	@Test void acceptsNamedDestinationsIncludingGalleryAliasesAndMixedThemes() {
		for (var input : List.of("경주, 바다에서 월정교까지", "강릉 안목해변, 파도 앞 커피 한 잔", "부산 흰여울길의 오후",
				"제주 성산일출봉의 첫 햇살", "전주 한옥마을, 처마 아래 하룻밤", "경주여행", "서울 야경",
				"제주도", "광안리에서", "부산광역시 관광", "월정교", "해운대", "첨성대", "경복궁",
				"제주도에서 2박 3일", "부산에서 1박 2일", "서울 3일 일정", "경주로 떠나요", "강릉에서 보내는 하루",
				"제주 서핑", "제주도에서 캠핑", "경주 홍보 영상")) {
			var suggestions = evidence(input);
			assertFalse(suggestions.places().isEmpty(), input);
			assertTrue(suggestions.placesPerFilm() >= 1 && suggestions.placesPerFilm() <= 4);
		}
	}

	@Test void storedDirectionRemainsReadableAndNewTravelChoicesDoNotUseGenericShots() {
		var mapper = new ObjectMapper();
		var shots = java.util.Map.of("찻잎", new FlowIdeas.Shot("찻잎을 덜어요.", "가까이 다가가요."));
		var previous = new FlowIdeas.Treatment("기존 기획", "전환", "이유", List.of("찻잎"), java.util.Map.of(), true, shots);
		assertEquals(previous, mapper.readValue(mapper.writeValueAsString(previous), FlowIdeas.Treatment.class));
		assertFalse(mapper.writeValueAsString(new FlowIdeas.Treatment("여행", "전환", "이유", List.of(), java.util.Map.of(), false)).contains("\"shots\""));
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

	@Test void sixDestinationsHaveEnoughVerifiedPhotosForDifferentRoutes() {
		for (var city : List.of("부산", "경주", "서울", "강릉", "전주", "제주")) {
			var choices = names(city + " 30초 관광 홍보 영상");
			assertEquals(12, choices.stream().distinct().count(), city);
			assertTrue(choices.stream().allMatch(name -> places.find(name).isPresent()));
		}
	}

	@Test void specificPlaceAndMoodSurvivePlanning() {
		var night = evidence("야경을 담은 부산 광안리 쇼츠");
		assertTrue(night.travel().themes().contains("야경"));
		assertEquals("광안리해수욕장", night.places().getFirst().name());
		assertEquals("정동진역", names("강릉 기차여행").getFirst());
		assertEquals("경주 첨성대", names("첨성대와 함께 역사 산책").getFirst());
	}

	@Test void followsOrderedNamesAndIgnoresContainedMatches() {
		assertEquals(List.of("광안리해수욕장", "해운대해수욕장"), names("부산 광안리에서 해운대로 가는 길").subList(0,2));
		assertEquals(List.of("동대문디자인플라자(DDP)", "북촌한옥마을 감고당길", "경복궁"), names("서울 DDP에서 북촌과 경복궁으로").subList(0,3));
		assertEquals(List.of("해운대 블루라인파크", "월정교"), names("해운대 블루라인파크에서 경주 월정교까지").subList(0,2));
		assertEquals(List.of("안목해변", "강릉 경포대"), names("강릉 안목해변에서 경포대로").subList(0,2));
		assertEquals("우도", names("제주 우도 여행").getFirst());
	}

	@Test void looksUpNamedLandmarksMissingFromAGalleryCityWithoutInventingAPhoto() {
		var city = mock(CityPromotionCatalog.class);
		var hint = new CityPromotionCatalog.SearchHint("경주", List.of(), "47", "경주시");
		when(city.localHint("경주")).thenReturn(java.util.Optional.of(hint));
		when(city.localCandidates(hint)).thenReturn(directory(List.of("경주 황리단길", "경주 대릉원 일원")));
		var lookup = evidence(new TravelDestinations(places, city), "경주 황리단길");
		assertEquals("경주 황리단길", lookup.places().getFirst().name());
		assertTrue(places.find("경주 황리단길").isEmpty());
		assertTrue(places.find("월정교").isPresent());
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
		var placesOutsideGallery = new TravelDestinations(places, city);
		var named = evidence(placesOutsideGallery, "포항 호미곶과 영일대").travel().landmarks();
		assertEquals(List.of("호미곶 해맞이광장", "영일대해수욕장"), named);
		assertTrue(named.stream().noneMatch(name -> places.find(name).isPresent()));
	}
}
