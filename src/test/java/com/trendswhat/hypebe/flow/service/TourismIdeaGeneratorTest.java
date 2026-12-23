package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.PlanningThread;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import com.trendswhat.hypebe.flow.repository.TourismPlaceRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.HostedTool;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TourismIdeaGeneratorTest {
	private final CityPromotionCatalog catalog = mock(CityPromotionCatalog.class);
	private final JdbcClient db = mock(JdbcClient.class);
	private final JsonMapper json = JsonMapper.builder().build();
	private final IdeaUsage usage = mock(IdeaUsage.class);
	private final OpenAiResponsesChatModel model = mock(OpenAiResponsesChatModel.class);
	private final LocalPlaces places = new LocalPlaces();
	private final TravelDestinations destinations = new TravelDestinations(places, catalog);
	private final TourismIdeaGenerator generator = new TourismIdeaGenerator(new TourismPlaceRepository(db, json), json, catalog, Optional.empty(),
			destinations, usage, model);
	private final String topic = "경주 월정교 주말 야경 여행, 개인 메모는 기기에 보관";
	private final FlowIdeas cards = new FlowIdeas(java.util.stream.Stream.of("idea-1", "idea-2", "idea-3").map(id ->
			new FlowIdeas.Idea(id, "월정교", "월정교 야경", "남천이 비추는 다리",
					new FlowIdeas.Lyrics("남천", "포크", List.of("다리", "물결", "밤")))).toList());

	TourismIdeaGeneratorTest() throws IOException {}

	@Test
	void extractsSearchEvidenceAndCardsFromOneCompleteResponse() {
		verifiedLandmark();
		var tool = new org.springframework.ai.chat.messages.part.UnknownPart("openai", "web_search_call", """
				{"status":"completed","id":"internal","action":{"type":"search","queries":["월정교 야경"],
				"sources":[{"url":"https://example.org/night"},{"url":"javascript:bad"}]}}
				""", null, java.util.Map.of());
		var text = json.writeValueAsString(java.util.Map.of("ideas", cards.ideas().stream().map(card ->
				java.util.Map.of("title", card.title(), "hook", card.hook(),
						"keyword", List.of("월정교", "반영", "등불").get(cards.ideas().indexOf(card)))).toList()));
		var message = AssistantMessage.builder().parts(List.of(tool, new AssistantMessage(text).getParts().getFirst())).build();
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(message))));
		var events = new java.util.ArrayList<PlanningThread.Step>();
		var result = generator.generate(topic, 42L, new PlanningProgress(events::add), cards.ideas(), "2안처럼 천천히");
		var ids = result.ideas().stream().map(card -> java.util.UUID.fromString(card.id())).toList();
		assertEquals(3, ids.stream().distinct().count());
		assertEquals(result, json.readValue(json.writeValueAsString(result), FlowIdeas.class));
		assertEquals(List.of("월정교", "반영", "등불"), result.ideas().stream().map(FlowIdeas.Idea::keyword).toList());
		assertTrue(result.ideas().stream().allMatch(card -> card.topic() == null && card.lyrics() == null));
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(prompt.capture());
		verify(model, never()).stream(any(Prompt.class));
		assertWebSearch(prompt.getValue());
		assertTrue(events.stream().anyMatch(step -> step.kind().equals("db") && step.details().contains("월정교")));
		var search = events.stream().filter(step -> step.kind().equals("web")).findFirst().orElseThrow();
		assertEquals(List.of("월정교 야경"), search.details());
		assertEquals(List.of("https://example.org/night"), search.sources());
		assertFalse(json.writeValueAsString(events).contains("internal"));
		verifyNoInteractions(usage);
	}

	@Test
	void publicSubjectsUseWebEvidenceWithoutTourismLookups() {
		var tool = new org.springframework.ai.chat.messages.part.UnknownPart("openai", "web_search_call", """
				{"status":"completed","action":{"type":"search","query":"SSAFY 교육 과정",
				"sources":[{"url":"https://www.ssafy.com/"}]}}
				""", null, java.util.Map.of());
		var text = new AssistantMessage("""
				{"summary":"교육생의 하루","ideas":[{"keyword":"하루","title":"역삼역에서 시작하는 하루","hook":"등원길"}]}
				""");
		var message = AssistantMessage.builder().parts(List.of(tool, text.getParts().getFirst())).build();
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(message))));
		var events = new java.util.ArrayList<PlanningThread.Step>();
		var result = generator.general("역삼역 SSAFY", List.of(), new PlanningProgress(events::add), true);
		assertEquals(1, result.ideas().size());
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(prompt.capture());
		var options = assertInstanceOf(OpenAiResponsesChatOptions.class, prompt.getValue().getOptions());
		assertEquals("required", options.getToolChoice());
		assertTrue(options.getInclude().contains("web_search_call.action.sources"));
		assertTrue(events.contains(new PlanningThread.Step("web", "웹 검색", List.of("SSAFY 교육 과정"),
				List.of("https://www.ssafy.com/"))));
		verifyNoInteractions(db, catalog);
	}

	@Test
	void acceptsOneOrTwoUsefulPitchesWithoutPadding() {
		for (int count : List.of(1, 2)) {
			var response = json.writeValueAsString(java.util.Map.of("summary", "추천 영상", "ideas",
					cards.ideas().subList(0, count)));
			when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(response)))));
			var result = generator.general("교육과 일상을 한 편에", List.of(), new PlanningProgress(step -> {}), false);
			assertEquals(count, result.ideas().size());
			assertEquals(result, json.readValue(json.writeValueAsString(result), FlowIdeas.class));
		}
	}

	private void verifiedLandmark() {
		when(catalog.exactLandmark(topic, Optional.empty())).thenReturn(Optional.of(
				new CityPromotionCatalog.Landmark("월정교", "경상북도 경주시", "남천을 가로지르는 다리")));
	}

	@Test
	void reservesTheOwnerOnceAndSendsOnlyCatalogEvidenceAndFixedTravelConditions() {
		verifiedLandmark();
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
				new Generation(new AssistantMessage(json.writeValueAsString(cards))))));
		var result = generator.generate(topic, 42L);
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		var ordered = inOrder(usage, model);
		ordered.verify(usage).reserve(42L);
		ordered.verify(model).call(prompt.capture());
		verifyNoMoreInteractions(usage, model);
		assertWebSearch(prompt.getValue());
		var data = prompt.getValue().getUserMessage().getText();
		assertTrue(data.contains("경주") && data.contains("월정교") && data.contains("주말") && data.contains("야경"));
		assertFalse(data.contains("개인 메모") || data.contains("기기에 보관"));
		assertTrue(result.ideas().stream().allMatch(card -> card.itinerary().equals(List.of("월정교"))));
	}

	private void assertWebSearch(Prompt prompt) {
		var options = assertInstanceOf(OpenAiResponsesChatOptions.class, prompt.getOptions());
		var fields = json.readTree(options.getOutputSchema()).at("/properties/ideas/items/properties");
		assertEquals(java.util.Set.of("keyword", "title", "hook"), fields.propertyNames());
		assertFalse(prompt.getSystemMessage().getText().contains("lyrics"));
		assertEquals("required", options.getToolChoice());
		assertNull(options.getMaxToolCalls());
		var search = assertInstanceOf(HostedTool.WebSearch.class, options.getHostedTools().getFirst());
		assertTrue(search.allowedDomains().isEmpty());
		assertEquals("high", search.searchContextSize());
	}

	@Test
	void researchesEvenCatalogRoutesAndKeepsTheSelectedStops() {
		var routes = new FlowIdeas(cards.ideas().stream().map(card -> new FlowIdeas.Idea(card.id(),
				card.topic(), card.title(), "기존 설명", card.lyrics(), List.of("월정교", "첨성대", "동궁과 월지"))).toList());
		when(catalog.ideasFor("경주 홍보영상")).thenReturn(Optional.of(routes));
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
				new Generation(new AssistantMessage(json.writeValueAsString(cards))))));
		var result = generator.generate("경주 홍보영상", 42L);
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(prompt.capture());
		assertWebSearch(prompt.getValue());
		assertTrue(prompt.getValue().getUserMessage().getText().contains("동궁과 월지"));
		assertEquals(routes.ideas().getFirst().itinerary(), result.ideas().getFirst().itinerary());
		assertEquals("남천이 비추는 다리", result.ideas().getFirst().hook());
	}

	@Test
	void removesCitationsWhenReadingGeneratedOrSavedCards() {
		var citation = " ([access.visitkorea.or.kr](https://access.visitkorea.or.kr/ms/detail.do?cotId=123))";
		var raw = json.writeValueAsString(cards)
				.replace("남천이 비추는 다리", "남천이 비추는 다리." + citation + citation + " (야경)")
				.replace("월정교 야경", "월정교 야경 https://example.org/night")
				.replace("물결", "물결 [기사](https://example.org/news)");
		var clean = json.readValue(raw, FlowIdeas.class);
		for (var card : clean.ideas()) {
			assertEquals("남천이 비추는 다리. (야경)", card.hook());
			assertEquals("월정교 야경", card.title());
			assertEquals("물결", card.lyrics().lines().get(1));
		}
	}

	@Test
	void studioUsesOnlyTheApiPlannerAndRejectsInvalidPromptsBeforeBilling() {
		var planner = mock(OpenAiIdeaPlanner.class);
		var studio = new TourismIdeaGenerator(new TourismPlaceRepository(db, json), json, catalog, Optional.of(planner), destinations, usage, model);
		when(planner.plan("경주 홍보영상", 42L, List.of())).thenReturn(cards);
		assertEquals(cards, studio.generate("경주 홍보영상", 42L));
		verify(planner).plan("경주 홍보영상", 42L, List.of());
		verify(catalog, never()).ideasFor(anyString());
		assertThrows(TravelDestination.Required.class, () -> generator.generate("경주 여행, 소스 코드 작성", 42L));
		for (var prompt : List.of("서울 맛집", "서울 카페 추천", "서울 박물관", "부산 광안리 호텔 예약")) {
			assertThrows(TravelDestination.Required.class, () -> generator.generate(prompt, 42L));
		}
		verifyNoInteractions(db, usage, model);
	}

	@Test
	void missingServiceAndExhaustedAllowanceStopBeforeCallingModel() {
		var disabled = new TourismIdeaGenerator(new TourismPlaceRepository(db, json), json, catalog, "disabled", Optional.empty(), destinations, usage);
		assertEquals(DomainException.Reason.UNAVAILABLE, assertThrows(DomainException.class,
				() -> disabled.generate(topic, 42L)).reason());
		verifyNoInteractions(usage);
		verifiedLandmark();
		doThrow(DomainException.limitReached()).when(usage).reserve(42L);
		assertEquals(DomainException.Reason.LIMIT_REACHED, assertThrows(DomainException.class,
				() -> generator.generate(topic, 42L)).reason());
		verifyNoInteractions(model);
	}

	@Test void restyleKeepsRoutesWithoutPayingForAnotherWebSearch() {
		var prior = cards.ideas().stream().map(card -> new FlowIdeas.Idea(card.id(), null,
				card.title(), card.hook(), null, List.of("월정교", "첨성대"))).toList();
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
				new Generation(new AssistantMessage(json.writeValueAsString(cards))))));
		var result = generator.restyle("영화 같은 분위기로", prior, new PlanningProgress(step -> {}));
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(prompt.capture());
		var options = assertInstanceOf(OpenAiResponsesChatOptions.class, prompt.getValue().getOptions());
		assertTrue(options.getHostedTools() == null || options.getHostedTools().isEmpty());
		assertEquals(prior.getFirst().itinerary(), result.ideas().getFirst().itinerary());
		verifyNoInteractions(catalog, db);
	}
}
