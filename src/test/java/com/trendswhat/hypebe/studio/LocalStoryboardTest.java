package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Map;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class LocalStoryboardTest {
	@Test void appliesSpecificDirectionsOnlyToTheirShotsAndPreservesTheOriginalSelection() {
		var route = List.of("월정교", "경주 불국사", "경주 대릉원 일원", "경주 첨성대");
		var idea = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "경주", "천년의 길", "밤의 다리", null, route);
		var note = "첫 장면은 월정교에서 가까이, 2번 컷은 처마를 보여 줘. 마지막은 첨성대로 마무리. 전체는 천천히.";
		var chosen = new Studio.Selection(Studio.IdeaKind.kind1, idea.title(), idea.hook(), Studio.AudioMode.SILENT, route, "  " + note);
		var mapper = new tools.jackson.databind.ObjectMapper();
		var restored = mapper.readValue(mapper.writeValueAsString(chosen), Studio.Selection.class);
		assertEquals(note, restored.direction());
		var cuts = LocalStoryboards.draft(idea, restored).cuts();
		assertTrue(cuts.getFirst().motion().contains("월정교"));
		assertTrue(cuts.get(1).motion().contains("처마"));
		assertFalse(cuts.get(2).motion().contains("처마"));
		assertTrue(cuts.getLast().motion().contains("마무리"));
		assertTrue(cuts.stream().allMatch(cut -> cut.motion().contains("천천히")));
		assertEquals(route, cuts.stream().map(Studio.Cut::place).toList());
		assertTrue(cuts.stream().allMatch(cut -> cut.lyric() == null));
		var old = new Studio.Selection(chosen.kind(), chosen.title(), chosen.hook(), chosen.audioMode(), route);
		assertFalse(mapper.writeValueAsString(old).contains("direction"));
		assertEquals(old, mapper.readValue(mapper.writeValueAsString(old), Studio.Selection.class));
	}

	@Test void koreanShotNumbersTakePriorityOverWordsLikeStart() {
		var route = List.of("월정교", "경주 불국사", "경주 첨성대");
		var idea = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "경주", "천년의 길", "밤의 다리", null, route);
		var selected = new Studio.Selection(Studio.IdeaKind.kind1, idea.title(), idea.hook(), Studio.AudioMode.SILENT, route,
				"두 번째 컷은 처마에서 시작. 세번째 장면은 밤하늘을 넓게 담아 줘.");
		var cuts = LocalStoryboards.draft(idea, selected).cuts();
		assertEquals("밤의 다리", cuts.getFirst().motion());
		assertEquals("두 번째 컷은 처마에서 시작", cuts.get(1).motion());
		assertEquals("세번째 장면은 밤하늘을 넓게 담아 줘", cuts.getLast().motion());
	}

	@Test void switchingASceneUsesTheSavedShotDescriptionAndMotionForThatChoice() {
		var initial = List.of("창가", "찻잎", "찻빛", "찻잔");
		var choices = List.of("창가", "찻잎", "찻빛", "찻잔", "물결");
		var shots = Map.of("찻잎", new FlowIdeas.Shot("스푼으로 덜어요.", "손끝을 따라가요."),
				"물결", new FlowIdeas.Shot("수면이 잔잔해져요.", "위에서 내려다봐요."));
		var style = new FlowIdeas.Treatment("한 잔의 과정", "전환", "이유", choices, Map.of(), true, shots);
		var idea = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "차 한 잔", "찻잔", "창가에서", null, initial, style);
		var changed = LocalStoryboards.verifiedRoute(idea, List.of("창가", "물결", "찻빛", "찻잔"));
		var selection = new Studio.Selection(Studio.IdeaKind.kind1, idea.title(), idea.hook(), Studio.AudioMode.INSTRUMENTAL, changed);
		var script = LocalStoryboards.draft(LocalStoryboards.forRoute(idea, changed), selection);
		assertEquals("수면이 잔잔해져요.", script.cuts().get(1).scene());
		assertEquals("위에서 내려다봐요.", script.cuts().get(1).motion());
		assertEquals("기본 연주곡 · 96 BPM", script.musicStyle());
		assertEquals(initial, idea.itinerary());
	}

	@Test void consecutiveShotsHaveDifferentDirectionEvenInOlderPlans() {
		for (var style : List.of("풍경의 크기", "걷는 사람의 시선", "빛과 여운")) {
			var route = List.of("첫인상", "가까이 본 풍경", "멀리서 본 풍경", "기억하고 싶은 순간");
			var idea = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "주제", "제목", "시작", null, route,
					new FlowIdeas.Treatment(style, "연결", "이유", route, Map.of(), true));
			var selection = new Studio.Selection(Studio.IdeaKind.kind1, idea.title(), idea.hook(), Studio.AudioMode.SILENT, route);
			var cuts = LocalStoryboards.draft(idea, selection).cuts();
			assertEquals(4, cuts.stream().map(Studio.Cut::scene).distinct().count());
			assertEquals(4, cuts.stream().map(Studio.Cut::motion).distinct().count());
		}
	}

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
