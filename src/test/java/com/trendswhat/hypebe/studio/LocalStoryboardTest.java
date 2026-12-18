package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Map;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class LocalStoryboardTest {
	@Test void changingTheOpeningStopUpdatesTheStoryAndKeepsTheAuthorityOfTheOriginalCard() {
		var original = List.of("바다", "숲", "언덕", "등대");
		var idea = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "대상", "바다로", "바다에서",
				new FlowIdeas.Lyrics("바다로", "피아노", List.of("바다에", "숲 너머", "등대 앞")), original,
				new FlowIdeas.Treatment("빛과 여운", "전환", "이유", original, Map.of(), false));
		var route = List.of("숲", "바다", "등대", "언덕");
		var revised = LocalStoryboards.forRoute(idea, route);
		assertEquals("숲 · 빛과 여운", revised.title());
		assertEquals("숲에서", revised.hook());
		assertEquals(List.of("숲에", "바다 너머", "언덕 앞"), revised.lyrics().lines());
		var selection = new Studio.Selection(Studio.IdeaKind.kind1, revised.title(), revised.hook(), Studio.AudioMode.INSTRUMENTAL, route);
		var script = LocalStoryboards.draft(revised, selection);
		assertEquals(revised.title(), script.title());
		assertEquals("숲에서", script.cuts().getFirst().motion());
		assertEquals("바다로", idea.title());
		assertSame(idea, LocalStoryboards.forRoute(idea, original));
	}

	@Test void onlyAcceptsUniqueStopsFromTheDisplayedChoices() {
		var route = List.of("바다","숲","언덕","등대");
		var choices = List.of("바다","숲","언덕","등대","산책로","카페");
		var idea = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "대상", "섬 여행", "첫 장면", null, route,
				new FlowIdeas.Treatment("빛과 여운", "전환", "이유", choices, Map.of(), false));
		assertEquals(route, LocalStoryboards.verifiedRoute(idea,List.of()));
		assertThrows(ResponseStatusException.class, () -> LocalStoryboards.verifiedRoute(idea, List.of("바다","숲","바다","등대")));
		assertThrows(ResponseStatusException.class, () -> LocalStoryboards.verifiedRoute(idea, List.of("바다","숲","미등록","등대")));
		var changed = LocalStoryboards.verifiedRoute(idea,List.of("바다","카페","언덕","등대"));
		var selection = new Studio.Selection(Studio.IdeaKind.kind1, idea.title(), idea.hook(), Studio.AudioMode.SILENT, changed);
		var script = LocalStoryboards.draft(idea, selection);
		assertEquals(changed, script.cuts().stream().map(Studio.Cut::place).toList());
		assertEquals(List.of(6,14,22,30), script.cuts().stream().map(Studio.Cut::endSecond).toList());
		assertNull(script.musicStyle());
	}
}
