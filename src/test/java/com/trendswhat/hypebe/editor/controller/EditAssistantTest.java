package com.trendswhat.hypebe.editor.controller;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.repository.EditRequestUsage;
import com.trendswhat.hypebe.editor.service.EditAssistant;
import com.trendswhat.hypebe.editor.service.EditorAccess;
import com.trendswhat.hypebe.flow.service.OpenAiTravelChat;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.repository.ProductionRepository;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EditAssistantTest {
	private final EditAssistant assistant = new EditAssistant(mock(OpenAiTravelChat.class), JsonMapper.builder().build());
	private final UUID id = UUID.randomUUID();
	private final Principal user = () -> "fixture";
	private final ProductionRepository productions = mock(ProductionRepository.class);
	private final EditRequestUsage usage = mock(EditRequestUsage.class);
	private final EditAssistant model = mock(EditAssistant.class);
	private final Production project = new Production();
	private final EditAssistantController controller;
	private final EditAssistant.Input input = new EditAssistant.Input("마지막 자막은 ‘여행’으로, 음악은 작게", 365,
			List.of(new EditAssistant.Cut(360, "도입"), new EditAssistant.Cut(720, "끝")),
			List.of(new EditAssistant.Music(0, 720, 32, false)), true, true, null);

	EditAssistantTest() {
		var users = mock(AuthService.class);
		when(users.userId(user)).thenReturn(7L);
		when(productions.find(id, 7L)).thenReturn(Optional.of(project));
		controller = new EditAssistantController(users, new EditorAccess(productions, mock(StudioRepository.class), usage), model);
	}

	private EditAssistantController.Request request(Boolean consent) {
		return new EditAssistantController.Request(UUID.randomUUID(), consent, input);
	}

	@Test void onlyConfirmedCompleteOwnedProjectsCanRequestASuggestion() {
		var req = request(true);
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> controller.suggest(UUID.randomUUID(), user, req)).reason());
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> controller.suggest(id, user, req)).reason());
		project.phase = Production.Phase.COMPLETE;
		assertThrows(ResponseStatusException.class, () -> controller.suggest(id, user, request(null)));
		assertThrows(ResponseStatusException.class, () -> controller.suggest(id, user, request(false)));
		verifyNoInteractions(model, usage);
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
				() -> controller.suggest(id, user, req)).getStatusCode());
		verifyNoInteractions(usage);
		when(model.available()).thenReturn(true);
		var suggestion = new EditAssistant.Suggestion("어떤 자막으로 바꿀까요?", List.of());
		when(model.suggest(input)).thenReturn(suggestion);
		assertEquals(suggestion, controller.suggest(id, user, req).getBody());
		var order = inOrder(usage, model);
		order.verify(usage).reserve(7L, req.requestId());
		order.verify(model).suggest(input);
		verify(productions, never()).save(any(), any(), any());
	}

	@Test void exhaustedQuotaCannotCallModel() {
		project.phase = Production.Phase.COMPLETE;
		when(model.available()).thenReturn(true);
		doThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS)).when(usage).reserve(eq(7L), any());
		assertThrows(ResponseStatusException.class, () -> controller.suggest(id, user, request(true)));
		verify(model, never()).suggest(any());
	}

	@Test void contextIsBoundedAndMustCoverTheWholeTimeline() {
		assertTrue(input.valid());
		assertFalse(new EditAssistant.Input("컷", 10, List.of(new EditAssistant.Cut(360, "장면")),
				List.of(), true, false, "").valid());
		assertFalse(new EditAssistant.Input("컷", 10, input.cuts(),
				List.of(new EditAssistant.Music(200, 200, 40, false)), true, false, "").valid());
		try (var factory = Validation.buildDefaultValidatorFactory()) {
			var invalid = new EditAssistant.Input("a".repeat(801), StudioTimeline.MAX_EDIT_FRAMES, input.cuts(), input.music(), true, false, null);
			assertEquals(2, factory.getValidator().validate(new EditAssistantController.Request(id, true, invalid)).size());
		}
	}

	private static final String RESPONSE = """
			{"question":"","actions":[
			{"kind":"CAPTION","start":360,"end":720,"value":null,"text":"여행"},
			{"kind":"VOLUME","start":0,"end":720,"value":22,"text":null}]}
			""";

	@Test void realChatBuilderSendsOnlyTheProjectionAndTreatsUserTextAsData() {
		var model = mock(ChatModel.class);
		when(model.getOptions()).thenReturn(ChatOptions.builder().build());
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(RESPONSE)))));
		var json = JsonMapper.builder().build();
		var service = new EditAssistant(new OpenAiTravelChat(ChatClient.builder(model), "test-key", "https://api.openai.com/v1"), json);
		var projection = new EditAssistant.Input("자막을 ‘{여행}’으로\n바꿔 줘", 44, input.cuts(), input.music(), true, false, "비 오는 날");
		assertEquals(2, service.suggest(projection).actions().size());
		var prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(model, times(1)).call(prompt.capture());
		assertEquals(json.valueToTree(projection), json.readTree(prompt.getValue().getUserMessage().getText()));
		assertFalse(prompt.getValue().getSystemMessage().getText().contains("{여행}"));
	}

	@Test void providerFailuresDoNotExposePromptsOrTriggerAutomaticRetries() {
		var model = mock(ChatModel.class);
		when(model.getOptions()).thenReturn(ChatOptions.builder().build());
		when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("provider details"));
		var service = new EditAssistant(new OpenAiTravelChat(ChatClient.builder(model), "test-key", "https://api.openai.com/v1"),
				JsonMapper.builder().build());
		var failure = assertThrows(DomainException.class, () -> service.suggest(input));
		assertEquals(DomainException.Reason.PROVIDER_FAILURE, failure.reason());
		assertNull(failure.detail());
		assertNull(failure.getCause());
		verify(model, times(1)).call(any(Prompt.class));
	}

	@Test void onlyBoundedTypedEditsOrOneQuestionCanLeaveTheServer() {
		assertEquals(2, assistant.parse(RESPONSE, input).actions().size());
		assertTrue(assistant.parse("""
				{"question":"어느 장면을 바꿀까요?","actions":[]}
				""", input).actions().isEmpty());
		for (var invalid : List.of(RESPONSE.replace("VOLUME", "SAVE"), RESPONSE.replace("22", "150"),
				RESPONSE.replace("22", "\"22\""), RESPONSE.replace("22", "2.5"), RESPONSE.replace("22", "null"),
				RESPONSE.replace("360", "-1"), RESPONSE.replace("720", "721"), RESPONSE.replace("여행", " "),
				RESPONSE.replace("VOLUME", "FADE_IN"), RESPONSE.replace("CAPTION", "MOVE")
						.replace("\"value\":null,\"text\":\"여행\"", "\"value\":1,\"text\":null"), RESPONSE.replace("\"\"", "\"확인\""),
				RESPONSE.replace("\"value\":22", "\"value\":22,\"approved\":true"),
				RESPONSE.replace("\"start\":360,", ""), "{\"question\":\"\",\"actions\":[]}")) {
			assertThrows(RuntimeException.class, () -> assistant.parse(invalid, input), invalid);
		}
	}
}
