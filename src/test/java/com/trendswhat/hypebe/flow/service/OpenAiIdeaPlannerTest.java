package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpenAiIdeaPlannerTest {
	private final ChatModel model = mock(ChatModel.class);
	private final JsonMapper json = JsonMapper.builder().build();
	private final LocalPlaces gallery = new LocalPlaces();
	private final CityPromotionCatalog catalog = mock(CityPromotionCatalog.class);
	private final TravelDestinations destinations = new TravelDestinations(gallery, catalog);
	private final IdeaUsage usage = mock(IdeaUsage.class);
	private final FlowRepository flows = mock(FlowRepository.class);
	private final String prompt = "경주 월정교 야경 여행, 개인 메모는 기기에 보관";
	private final long owner = 77L;
	private final UUID id = UUID.randomUUID();
	private final OpenAiIdeaPlanner planner;
	private final FlowIdeaService service;
	private final AtomicReference<List<FlowIdeas.Idea>> saved = new AtomicReference<>();

	OpenAiIdeaPlannerTest() throws IOException {
		when(model.getOptions()).thenReturn(OpenAiChatOptions.builder()
				.model("test-default-model").reasoningEffort("medium").build());
		var chat = new OpenAiTravelChat(ChatClient.builder(model), "test", "https://api.openai.com/v1");
		planner = new OpenAiIdeaPlanner(chat, destinations, gallery, usage, json);
		var generator = new TourismIdeaGenerator(null, json, catalog, Optional.of(planner), destinations, usage, null);
		service = new FlowIdeaService(flows, generator, catalog, Optional.of(planner), destinations, mock(VideoConversation.class), mock(IdeaUsage.class));
		when(flows.lockForGeneration(id, owner)).thenAnswer(call ->
				Optional.of(new Flow(prompt, saved.get())));
		doAnswer(call -> {
			FlowIdeas cards = call.getArgument(2);
			saved.set(json.readValue(json.writeValueAsString(cards), FlowIdeas.class).ideas());
			return null;
		}).when(flows).saveIdeas(eq(id), eq(owner), any());
	}

	private OpenAiIdeaPlanner.Pitch pitch(int i) {
		return new OpenAiIdeaPlanner.Pitch("야경", "월정교의 밤 " + i, "남천 위 다리를 비추는 불빛 " + i, "빛의 대비",
				"처마 끝에서 물결로", "강물의 반사광을 따라가요.", List.of(1),
				new FlowIdeas.Lyrics("남천", "재즈", List.of("물결", "불빛", "돌아오는 길")));
	}

	private ChatResponse response(List<OpenAiIdeaPlanner.Pitch> pitches) {
		var reply = json.writeValueAsString(new OpenAiIdeaPlanner.Reply(pitches));
		return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
	}

	@Test void threeFirstThenFiveSinglesPersistInOrderAndAllRetriesAreIdempotent() {
		when(model.call(any(Prompt.class))).thenAnswer(call -> saved.get() == null
				? response(List.of(pitch(1), pitch(2), pitch(3))) : response(List.of(pitch(saved.get().size() + 1))));
		var first = service.getOrGenerate(id, owner);
		assertEquals(3, first.ideas().size());
		assertEquals(first, service.getOrGenerate(id, owner));
		assertTrue(first.ideas().stream().allMatch(card -> card.itinerary().equals(List.of("월정교"))
				&& card.treatment().photos().containsKey("월정교")));
		for (int i = 3; i < 8; i++) {
			var next = service.addRecommendation(id, owner, i, prompt);
			assertEquals(i+1, next.ideas().size());
			assertEquals(next, service.addRecommendation(id, owner, i, prompt));
			assertEquals(next, service.getOrGenerate(id, owner));
		}
		assertEquals(IntStream.rangeClosed(1,8).mapToObj(i -> pitch(i).title()).toList(), saved.get().stream().map(FlowIdeas.Idea::title).toList());
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> service.addRecommendation(id, owner, 8, prompt)).reason());
		assertThrows(DomainException.class, () -> planner.plan(prompt, owner, saved.get()));
		var nine = new java.util.ArrayList<>(saved.get());
		nine.add(saved.get().getFirst());
		assertThrows(IllegalArgumentException.class, () -> new FlowIdeas(nine));
		var request = ArgumentCaptor.forClass(Prompt.class);
		verify(model, times(6)).call(request.capture());
		verify(usage, times(6)).reserve(owner);
		verify(flows, times(6)).saveIdeas(eq(id), eq(owner), any());
		for (var plan : request.getAllValues()) {
			var payload = json.readTree(plan.getUserMessage().getText());
			assertEquals(1, payload.path("lightSequence").size());
			assertEquals("밤", payload.path("lightSequence").path(0).asString());
			var options = assertInstanceOf(OpenAiChatOptions.class, plan.getOptions());
			assertEquals("gpt-6.1-terra", options.getModel());
			assertEquals("none", options.getReasoningEffort());
			assertEquals("low", options.getVerbosity());
			assertEquals(false, options.getStore());
			assertEquals(0, options.getMaxRetries());
			var ideas = json.readTree(options.getOutputSchema()).path("properties").path("ideas");
			int count = plan == request.getAllValues().getFirst() ? 3 : 1;
			assertEquals(count, ideas.path("minItems").asInt());
			assertEquals(count, ideas.path("maxItems").asInt());
			var stops = ideas.path("items").path("properties").path("stops");
			assertEquals(1, stops.path("minItems").asInt());
			assertEquals(1, stops.path("maxItems").asInt());
			assertEquals(1, stops.path("items").path("maximum").asInt());
		}
		assertEquals("test-default-model", model.getOptions().getModel());
		var initial = request.getAllValues().getFirst().getUserMessage().getText();
		assertTrue(initial.contains("월정교") && initial.contains("야경") && initial.contains("\"numberOfIdeas\":3"));
		assertFalse(initial.contains("개인 메모"));
		var last = request.getValue().getUserMessage().getText();
		assertTrue(last.contains(pitch(7).title()) && last.contains("\"numberOfIdeas\":1"));
	}

	@Test void failureDuplicateOrWrongSizeNeverReplacesEarlierCardsOrRetriesTheProvider() {
		when(model.call(any(Prompt.class))).thenReturn(response(List.of(pitch(1),pitch(2),pitch(3))))
				.thenReturn(response(List.of(pitch(1)))).thenReturn(response(List.of(pitch(4), pitch(5))))
				.thenThrow(new IllegalStateException("provider unavailable"));
		var initial = service.getOrGenerate(id, owner);
		for (int i=0; i<3; i++) {
			assertEquals(DomainException.Reason.PROVIDER_FAILURE, assertThrows(DomainException.class,
					() -> service.addRecommendation(id, owner, 3, prompt)).reason());
			assertEquals(initial.ideas(), saved.get());
		}
		verify(flows).saveIdeas(eq(id), eq(owner), any());
		verify(model, times(4)).call(any(Prompt.class));
	}

	@Test void staleTopicsOtherOwnersAndCompletedProjectsCannotStartAnotherRequest() {
		when(model.call(any(Prompt.class))).thenReturn(response(List.of(pitch(1),pitch(2),pitch(3))));
		var initial = service.getOrGenerate(id, owner);
		assertThrows(DomainException.class, () -> service.addRecommendation(id, owner + 1, 3, prompt));
		assertThrows(DomainException.class, () -> service.addRecommendation(id, owner, 3, "부산 야경"));
		assertThrows(DomainException.class, () -> service.addRecommendation(id, owner, 7, prompt));
		when(flows.hasStudio(id)).thenReturn(true);
		assertThrows(DomainException.class, () -> service.addRecommendation(id, owner, 3, prompt));
		assertEquals(initial.ideas(), saved.get());
		verify(usage).reserve(owner);
		verify(model).call(any(Prompt.class));
	}

	@Test void disabledConnectionAndNonTravelRequestsNeverFallBackToTemplates() {
		var offline = new OpenAiIdeaPlanner(new OpenAiTravelChat(ChatClient.builder(model), "disabled", "https://api.openai.com/v1"),
				destinations, gallery, usage, json);
		assertEquals(DomainException.Reason.UNAVAILABLE, assertThrows(DomainException.class,
				() -> offline.plan("경주 여행", owner, List.of())).reason());
		assertThrows(TravelDestination.Required.class, () -> planner.plan("비 오는 날 따뜻한 차 한 잔",owner,List.of()));
		assertThrows(TravelDestination.Required.class, () -> planner.plan("서울 맛집", owner, List.of()));
		doThrow(DomainException.limitReached()).when(usage).reserve(owner);
		assertEquals(DomainException.Reason.LIMIT_REACHED, assertThrows(DomainException.class, () -> service.getOrGenerate(id,owner)).reason());
		verify(model, never()).call(any(Prompt.class));
		verify(flows, never()).saveIdeas(any(), anyLong(), any());
	}

	@Test void onlyCatalogNumbersAndRequestedOrderAreAccepted() {
		var topic = "부산 광안리에서 해운대로 가는 길";
		var places = OpenAiIdeaPlanner.evidence(destinations.resolve(topic).orElseThrow(), topic);
		assertEquals(places.travel().candidates(), OpenAiIdeaPlanner.itinerary(places, List.of(1,2)));
		for (var invalid : List.of(List.of(1,1), List.of(2,1), List.of(1,3), List.of(1), List.of(0,1)))
			assertThrows(IllegalArgumentException.class, () -> OpenAiIdeaPlanner.itinerary(places,invalid));
	}
}
