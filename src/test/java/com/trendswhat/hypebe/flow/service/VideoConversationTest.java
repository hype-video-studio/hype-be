package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.PlanningThread;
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
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoConversationTest {
	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void streamsTheAnswerOnlyAndSendsPriorConversationWithoutToolPayloads() {
		var model = mock(ChatModel.class);
		when(model.getOptions()).thenReturn(OpenAiChatOptions.builder().model("test-model").build());
		when(model.stream(any(Prompt.class))).thenReturn(Flux.just("{\"answer\":\"안녕", "하세요!\",",
				"\"action\":\"CHAT\",\"topic\":\"\"}").map(text ->
				new ChatResponse(List.of(new Generation(new AssistantMessage(text))))));
		var chat = new OpenAiTravelChat(ChatClient.builder(model), "test", "https://api.openai.com/v1");
		var conversation = new VideoConversation(chat, json);
		var previous = new PlanningThread.Turn("안녕", "반가워요",
				List.of(new PlanningThread.Step("web", "hidden", List.of())), List.of(), 9);
		var events = new ArrayList<PlanningThread.Step>();
		var answer = conversation.respond(List.of(previous), "아이디어가 필요해", new PlanningProgress(events::add));
		assertEquals(VideoConversation.Action.CHAT, answer.action());
		assertEquals(List.of("안녕", "하세요!"), events.stream().map(PlanningThread.Step::label).toList());
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(model).stream(prompt.capture());
		var input = prompt.getValue().getUserMessage().getText();
		assertTrue(input.contains("반가워요") && input.contains("아이디어가 필요해"));
		assertFalse(input.contains("hidden"));
	}

	@Test
	void discussesBeforePlanningAndPersistsGeneralIdeasWithoutAPlaceLookup() {
		var flows = mock(FlowRepository.class);
		var generator = mock(TourismIdeaGenerator.class);
		var catalog = mock(CityPromotionCatalog.class);
		var destinations = mock(TravelDestinations.class);
		var chat = mock(VideoConversation.class);
		var usage = mock(IdeaUsage.class);
		var service = new FlowIdeaService(flows, generator, catalog, Optional.empty(), destinations, chat, usage);
		var id = UUID.randomUUID();
		var progress = new PlanningProgress(step -> {});
		when(flows.claimPlanning(eq(id), eq(3L), any())).thenReturn(new Flow("안녕", null));
		when(chat.respond(List.of(), "안녕", progress)).thenReturn(new VideoConversation.Reply("어떤 이야기가 좋으세요?", VideoConversation.Action.CHAT, ""));
		var first = service.plan(id, 3L, "안녕", "", 0, progress);
		assertTrue(first.turns().getFirst().ideas().isEmpty());
		verifyNoInteractions(generator);
		when(flows.claimPlanning(eq(id), eq(3L), any())).thenReturn(new Flow("안녕", null, first));
		var message = "집에서 딸기 라테를 만드는 영상";
		when(chat.respond(first.turns(), message, progress)).thenReturn(new VideoConversation.Reply("홈카페로 해볼게요.", VideoConversation.Action.GENERAL, "홈카페"));
		var cards = new FlowIdeas(java.util.stream.Stream.of("idea-1", "idea-2", "idea-3").map(ideaId ->
				new FlowIdeas.Idea(ideaId, "라테", "딸기 라테", "우유를 부어요", null)).toList());
		when(generator.general("홈카페", List.of(), progress, false)).thenThrow(new IllegalStateException("provider unavailable")).thenReturn(cards);
		var checkpoint = service.plan(id, 3L, "안녕", message, 1, progress);
		verify(flows).saveThread(eq(id), eq(3L), eq("안녕"), isNull(), eq(checkpoint), any());
		assertNotNull(checkpoint.pending());
		var saved = json.readValue(json.writeValueAsString(checkpoint), PlanningThread.class);
		when(flows.claimPlanning(eq(id), eq(3L), any())).thenReturn(new Flow("안녕", null, saved));
		assertThrows(IllegalStateException.class, () -> service.completePitches(id, 3L, checkpoint, progress));
		verify(flows).releasePlanning(eq(id), any());
		var replay = service.plan(id, 3L, "안녕", message, 1, progress);
		assertEquals(checkpoint, replay);
		var second = service.completePitches(id, 3L, replay, progress);
		verify(chat, times(1)).respond(first.turns(), message, progress);
		assertNull(second.pending());
		assertEquals(2, second.turns().size());
		assertTrue(second.general());
		assertEquals(second, json.readValue(json.writeValueAsString(second), PlanningThread.class));
		verify(flows).saveThread(eq(id), eq(3L), eq("홈카페"), eq(cards), eq(second), any());
		when(flows.claimPlanning(eq(id), eq(3L), any())).thenReturn(new Flow("홈카페", cards.ideas(), second));
		assertEquals(second, service.plan(id, 3L, "안녕", message, 1, progress));
		assertThrows(DomainException.class, () -> service.plan(id, 3L, "안녕", "다른 요청", 1, progress));
		verify(usage, times(2)).reserve(3L);
		verifyNoInteractions(destinations, catalog);
	}
}
