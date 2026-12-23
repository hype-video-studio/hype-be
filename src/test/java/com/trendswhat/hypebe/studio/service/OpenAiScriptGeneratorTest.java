package com.trendswhat.hypebe.studio.service;

import java.util.List;

import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import com.trendswhat.hypebe.flow.service.OpenAiTravelChat;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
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
	private static TravelDestinations destinations() {
		var destinations = mock(TravelDestinations.class);
		when(destinations.brief(any())).thenReturn(new TravelBrief("경주", List.of("월정교"), List.of("산책"), List.of("월정교")));
		when(destinations.place(any())).thenAnswer(call -> call.getArgument(0));
		return destinations;
	}

	@Test
	void onlyEnablesTheConfiguredOpenAiScriptModelAtTheOfficialApi() {
		assertTrue(OpenAiTravelChat.isOfficialEndpoint("https://api.openai.com/v1"));
		assertTrue(OpenAiTravelChat.isOfficialEndpoint("https://api.openai.com/v1/"));
		assertFalse(OpenAiTravelChat.isOfficialEndpoint("https://apihub.agnes-ai.com/v1"));
		assertFalse(OpenAiTravelChat.isOfficialEndpoint("https://api.openai.com.example.com/v1"));
		assertFalse(OpenAiTravelChat.isOfficialEndpoint("http://api.openai.com/v1"));
	}

	@Test
	void cannotGenerateThroughAnOpenAiCompatibleEndpoint() {
		var builder = mock(ChatClient.Builder.class);
		var chat = mock(ChatClient.class);
		when(builder.build()).thenReturn(chat);
		var writer = new OpenAiScriptGenerator(new OpenAiTravelChat(builder, "test-key", "https://apihub.agnes-ai.com/v1"),
				new ObjectMapper(), mock(CityPromotionCatalog.class), destinations());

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
		var writer = new OpenAiScriptGenerator(new OpenAiTravelChat(ChatClient.builder(model), "test-key", "https://api.openai.com/v1"),
				new ObjectMapper(), mock(CityPromotionCatalog.class), destinations());
		var selection = new Studio.Selection("story", "경주 여행", "비공개 문구", Studio.AudioMode.SILENT,
				List.of(), "천천히 넓게, 이 메모는 기기에만");
		var draft = writer.generate("경주 월정교만 보여주는 영상", selection);

		var request = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(request.capture());
		assertTrue(request.getValue().getSystemMessage().getText().contains("every cut must keep that exact landmark"));
		var input = request.getValue().getUserMessage().getText();
		assertTrue(input.contains("경주") && input.contains("월정교"));
		assertTrue(input.contains("천천히") && input.contains("넓은 전경"));
		assertFalse(input.contains("비공개 문구") || input.contains("이 메모는 기기에만") || input.contains("보여주는 영상"));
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
		var writer = new OpenAiScriptGenerator(new OpenAiTravelChat(ChatClient.builder(model), "test-key", "https://api.openai.com/v1"),
				json, mock(CityPromotionCatalog.class), destinations());
		var itinerary = new Studio.Selection("story", "경주 여행", "여행", Studio.AudioMode.SILENT, stops);
		var photo = new Studio.Photo("https://tong.visitkorea.or.kr/entrance.jpg", "https://example.com", "Archive", "CC0");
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

	@Test
	void sendsOnlyTheOrderedLightingPlanAndSkipsAnUntimedReferenceForTimedShots() {
		var model = mock(ChatModel.class);
		var json = new ObjectMapper();
		var stops = List.of("월정교");
		var result = new Studio.Draft("경주", "", List.of(at("월정교")));
		when(model.getOptions()).thenReturn(ChatOptions.builder().build());
		when(model.call(any(Prompt.class))).thenReturn(
				new ChatResponse(List.of(new Generation(new AssistantMessage(json.writeValueAsString(result))))));
		var writer = new OpenAiScriptGenerator(new OpenAiTravelChat(ChatClient.builder(model), "test-key", "https://api.openai.com/v1"),
				json, mock(CityPromotionCatalog.class), destinations());
		var selected = new Studio.Selection("idea-1", "다리", "교각", Studio.AudioMode.SILENT, stops,
				"두 번째 컷은 오후에 천천히. 개인 메모");
		var photo = new Studio.Photo("https://tong.visitkorea.or.kr/day.jpg", null, "Gallery", "CC0");
		writer.generate("월정교 아침부터 밤까지, 비공개 문구", selected,
				() -> List.of(new ScriptGenerator.PhotoInput("월정교", photo, new byte[] { 1 })));
		var sent = ArgumentCaptor.forClass(Prompt.class);
		verify(model).call(sent.capture());
		var user = sent.getValue().getUserMessage();
		assertTrue(user.getMedia().isEmpty());
		assertTrue(user.getText().contains(json.writeValueAsString(List.of("아침", "낮", "일몰", "밤"))));
		assertTrue(user.getText().contains("\"2\":\"오후\""));
		assertFalse(user.getText().contains("개인 메모") || user.getText().contains("비공개 문구"));
		assertTrue(sent.getValue().getSystemMessage().getText().contains("lighting.byCut"));
	}

	@Test
	void blocksUnverifiedStopsAndNonPublicImagesBeforeCallingChat() {
		var builder = mock(ChatClient.Builder.class);
		var chat = mock(ChatClient.class);
		when(builder.build()).thenReturn(chat);
		var destinations = destinations();
		when(destinations.place("미등록 장소")).thenThrow(new TravelDestination.Required());
		var writer = new OpenAiScriptGenerator(new OpenAiTravelChat(builder, "test-key", "https://api.openai.com/v1"),
				new ObjectMapper(), mock(CityPromotionCatalog.class), destinations);
		var unknown = new Studio.Selection("idea-1", "경주", "야경", Studio.AudioMode.SILENT, List.of("미등록 장소"));
		assertThrows(TravelDestination.Required.class, () -> writer.generate("경주 여행", unknown));
		var selected = new Studio.Selection("idea-1", "경주", "야경", Studio.AudioMode.SILENT, List.of("월정교"));
		var upload = Studio.Photo.local(Studio.PhotoOrigin.UPLOAD, "upload", "hash");
		var publicPhoto = new Studio.Photo("https://tong.visitkorea.or.kr/1.jpg", "", "", "");
		for (var input : List.of(new ScriptGenerator.PhotoInput("월정교", upload, new byte[]{1}),
				new ScriptGenerator.PhotoInput("경복궁", publicPhoto, new byte[]{1}))) {
			assertThrows(TravelDestination.Required.class, () -> writer.generate("경주 여행", selected, () -> List.of(input)));
		}
		verifyNoInteractions(chat);
	}

	@Test
	void writesGeneralStoryboardsWithoutAnyTourismLookupAndReadsLegacySelections() {
		var model = mock(ChatModel.class);
		var json = new ObjectMapper();
		var catalog = mock(CityPromotionCatalog.class);
		var destinations = mock(TravelDestinations.class);
		var draft = new Studio.Draft("딸기 라테", "", List.of(at("딸기"), at("우유"), at("유리잔")));
		when(model.getOptions()).thenReturn(ChatOptions.builder().build());
		when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
				new Generation(new AssistantMessage(json.writeValueAsString(draft))))));
		var writer = new OpenAiScriptGenerator(new OpenAiTravelChat(ChatClient.builder(model), "test", "https://api.openai.com/v1"),
				json, catalog, destinations);
		var selection = new Studio.Selection("idea-1", "딸기 라테", "딸기를 씻어요", Studio.AudioMode.SILENT,
				List.of(), "재료를 하나씩 보여줘", true);
		assertEquals(draft, writer.generate("홈카페", selection));
		verifyNoInteractions(catalog, destinations);
		assertFalse(json.readValue("""
				{"kind":"kind1","title":"경주","hook":"월정교","audioMode":"SILENT"}
				""", Studio.Selection.class).general());
	}

	private static Studio.DraftCut at(String place) {
		return new Studio.DraftCut(place, place, "", "", "", 10, false);
	}
}
