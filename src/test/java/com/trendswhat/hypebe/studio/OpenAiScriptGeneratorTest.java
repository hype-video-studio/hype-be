package com.trendswhat.hypebe.studio;

import java.util.List;

import com.trendswhat.hypebe.flow.service.CityPromotionCatalog;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OpenAiScriptGeneratorTest {
	@Test
	void onlyEnablesTheConfiguredOpenAiScriptModelAtTheOfficialApi() {
		assertTrue(OpenAiScriptGenerator.isOfficialEndpoint("https://api.openai.com/v1"));
		assertTrue(OpenAiScriptGenerator.isOfficialEndpoint("https://api.openai.com/v1/"));
		assertFalse(OpenAiScriptGenerator.isOfficialEndpoint("https://apihub.agnes-ai.com/v1"));
		assertFalse(OpenAiScriptGenerator.isOfficialEndpoint("https://api.openai.com.example.com/v1"));
		assertFalse(OpenAiScriptGenerator.isOfficialEndpoint("http://api.openai.com/v1"));
	}

	@Test
	void cannotGenerateThroughAnOpenAiCompatibleEndpoint() {
		var builder = mock(ChatClient.Builder.class);
		var chat = mock(ChatClient.class);
		when(builder.build()).thenReturn(chat);
		var writer = new OpenAiScriptGenerator(builder, new ObjectMapper(), mock(CityPromotionCatalog.class),
				"test-key", "https://apihub.agnes-ai.com/v1");

		assertFalse(writer.available());
		assertThrows(IllegalStateException.class, () -> writer.generate("경주 월정교", null));
		verifyNoInteractions(chat);
	}

	@Test
	void passesTheRealPlaceConstraintAndReadsTheStructuredStoryboard() {
		var model = mock(ChatModel.class);
		when(model.getOptions()).thenReturn(ChatOptions.builder().build());
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("""
				{"title":"남천을 건너는 월정교","musicStyle":"","cuts":[
				  {"title":"남천 건너","place":"경주 월정교","scene":"남천 건너 월정교 전체가 보인다.",
				   "motion":"Slow push toward Woljeonggyo Bridge.","lyric":"","seconds":10,"continuePrevious":false}
				]}
				""")))));
		var writer = new OpenAiScriptGenerator(ChatClient.builder(model), new ObjectMapper(), mock(CityPromotionCatalog.class),
				"test-key", "https://api.openai.com/v1");
		var selection = new Studio.Selection(Studio.IdeaKind.story, "경주 여행", "조용한 아침", Studio.AudioMode.SILENT);
		var draft = writer.generate("경주 월정교만 보여주는 영상", selection);

		var request = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(request.capture());
		assertTrue(request.getValue().getSystemMessage().getText().contains("every cut must keep that exact landmark"));
		assertTrue(request.getValue().getUserMessage().getText().contains("경주 월정교만 보여주는 영상"));
		assertEquals("경주 월정교", draft.cuts().getFirst().place());
	}

	@Test
	void requiresEveryVerifiedStopAndRejectsSingleLandmarkCityDrafts() {
		var stops = List.of("경주 대릉원 일원", "경주 첨성대", "월정교");
		var cuts = stops.stream().map(OpenAiScriptGeneratorTest::at).toList();
		assertTrue(OpenAiScriptGenerator.coversRoute(new Studio.Draft("경주", "", cuts), stops));
		assertFalse(OpenAiScriptGenerator.coversRoute(new Studio.Draft("경주", "",
				List.of(at("경주 첨성대"), at("경주 첨성대"), at("경주 첨성대"))), stops));
		assertFalse(OpenAiScriptGenerator.coversRoute(new Studio.Draft("경주", "", cuts.reversed()), stops));
	}

	@Test
	void sendsTheSelectedPublicPhotoAndItsPlaceInTheSameStoryboardRequest() {
		var model = mock(ChatModel.class);
		var json = new ObjectMapper();
		var stops = List.of("경주 첨성대", "경주월드 어뮤즈먼트", "경주 보문관광단지");
		var result = new Studio.Draft("경주", "", stops.stream().map(OpenAiScriptGeneratorTest::at).toList());
		when(model.getOptions()).thenReturn(ChatOptions.builder().build());
		when(model.call(any(Prompt.class))).thenReturn(
				new ChatResponse(List.of(new Generation(new AssistantMessage(json.writeValueAsString(result))))));
		var writer = new OpenAiScriptGenerator(ChatClient.builder(model), json, mock(CityPromotionCatalog.class),
				"test-key", "https://api.openai.com/v1");
		var itinerary = new Studio.Selection(Studio.IdeaKind.story, "경주 여행", "여행", Studio.AudioMode.SILENT, stops);
		var photo = new Studio.Photo("https://example.com/entrance.jpg", "https://example.com", "Archive", "CC0");
		byte[] bytes = {1, 2, 3};

		writer.generate("경주 전체를 보여주세요", itinerary,
				() -> List.of(new ScriptGenerator.PhotoInput(stops.get(1), photo, bytes)));

		var request = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(request.capture());
		var user = request.getValue().getUserMessage();
		assertTrue(user.getText().contains("1. 경주월드 어뮤즈먼트"));
		assertEquals(1, user.getMedia().size());
		assertArrayEquals(bytes, user.getMedia().getFirst().getDataAsByteArray());
	}

	private static Studio.DraftCut at(String place) {
		return new Studio.DraftCut(place, place, "", "", "", 10, false);
	}
}
