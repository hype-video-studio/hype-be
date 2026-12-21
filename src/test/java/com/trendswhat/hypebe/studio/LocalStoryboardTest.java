package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Map;

import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class LocalStoryboardTest {
	private final List<String> stops = List.of("경주 첨성대", "경주 불국사", "월정교");
	private final FlowIdeas.Idea saved = new FlowIdeas.Idea("idea-1", "경주", "야경", "남천의 빛", null, stops);

	@Test void keepsExistingRoutesAndOnlyAllowsUniqueCatalogStops() {
		assertEquals(stops, LocalStoryboards.approvedRoute(saved, List.of()));
		assertEquals(stops.reversed(), LocalStoryboards.approvedRoute(saved, stops.reversed()));
		var planned = new FlowIdeas.Idea(saved.id(), saved.topic(), saved.title(), saved.hook(), null, stops,
				new FlowIdeas.Treatment("야경", "빛", "달빛", List.of("경주 첨성대", "경주 불국사", "월정교", "대릉원"), Map.of(), false));
		var changed = List.of("대릉원", "월정교", "경주 불국사");
		assertEquals(changed, LocalStoryboards.approvedRoute(planned, changed));
		assertThrows(ResponseStatusException.class, () -> LocalStoryboards.approvedRoute(saved, changed));
		assertThrows(ResponseStatusException.class, () -> LocalStoryboards.approvedRoute(planned, List.of("월정교", "월정교", "대릉원")));
		assertThrows(ResponseStatusException.class, () -> LocalStoryboards.approvedRoute(planned, List.of("대릉원")));
	}

	@Test void keepsSingleLandmarkAndEmptyLegacyRoutesWithoutInventingGenericShots() {
		var single = new FlowIdeas.Idea(saved.id(), "경주", "월정교", "밤", null, List.of("월정교"));
		assertEquals(List.of("월정교"), LocalStoryboards.approvedRoute(single, List.of()));
		var old = new FlowIdeas.Idea(saved.id(), "경주", "경주 여행", "야경", null);
		assertTrue(LocalStoryboards.approvedRoute(old, List.of()).isEmpty());
	}

	@Test void selectsByIdEvenWhenReorderedCardsHaveIdenticalCopy() {
		var extra = new FlowIdeas.Idea("idea-4", "경주", saved.title(), saved.hook(), null, List.of("월정교"));
		var selection = new Studio.Selection(extra.id(), saved.title(), saved.hook(), Studio.AudioMode.SILENT);
		assertSame(extra, selection.savedCard(List.of(saved, extra)));
		assertSame(extra, selection.savedCard(List.of(extra, saved)));
		assertThrows(ResponseStatusException.class, () -> selection.savedCard(List.of(saved)));
		assertThrows(IllegalArgumentException.class, () -> new FlowIdeas(List.of(saved, extra, saved)));
	}

	@Test void legacyCardAndSelectionResolveToTheSameStableId() {
		var json = tools.jackson.databind.json.JsonMapper.builder().build();
		var card = json.readValue("""
				{"kind":"kind2","title":"경주","hook":"달빛"}
				""", FlowIdeas.Idea.class);
		var selection = json.readValue("""
				{"kind":"kind2","title":"경주","hook":"달빛","audioMode":"SILENT"}
				""", Studio.Selection.class);
		assertSame(card, selection.savedCard(List.of(card)));
		assertEquals(card.id(), json.valueToTree(card).get("id").asString());
		assertEquals(card.id(), json.valueToTree(selection).get("ideaId").asString());
		assertFalse(json.valueToTree(card).has("kind"));
		assertFalse(json.valueToTree(selection).has("kind"));
	}
}
