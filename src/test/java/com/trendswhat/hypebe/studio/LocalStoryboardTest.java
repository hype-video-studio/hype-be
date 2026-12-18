package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Map;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class LocalStoryboardTest {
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
