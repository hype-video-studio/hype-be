package com.trendswhat.hypebe.editor.domain;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProductionScenesTest {
	private Studio.Version film(String first, String second) {
		var script = new Studio.Script("오사카", "", List.of(
				new Production.Scene("도입", "거리", first, false).cut(0),
				new Production.Scene("결말", "강변", second, false).cut(1)), null, false);
		return new Studio.Version(null, true, null, script, List.of(), null, List.of());
	}

	@Test void mapsLocalClocksToFullFilmWithoutChangingMediaOrAddingCaptions() {
		var source = film("9:16, 0–15초. [0~3초] 아침: 골목이 열린다.\n[3초부터 8초까지] 횡단보도\n[8-15s] 차창",
				"[00:00–00:04.5] 강의 불빛: 멀리서 다가간다.\n[00:04.5–00:10] 다리\n[10s to 15s] 불꽃");
		var cuts = source.sourceCuts();
		assertEquals(List.of(0, 72, 192, 360, 468, 600), cuts.stream().map(StudioTimeline.SourceCut::startFrame).toList());
		assertEquals(List.of(0, 0, 0, 1, 1, 1), cuts.stream().map(StudioTimeline.SourceCut::scriptIndex).toList());
		assertEquals("아침", cuts.getFirst().title());
		assertEquals("강의 불빛: 멀리서 다가간다.", cuts.get(3).scene());
		assertEquals(720, cuts.getLast().endFrame());
		assertEquals(2, source.script().cuts().size());
		var original = StudioTimeline.original(cuts);
		var labels = StudioTimeline.sourceSpans(original.clips(), source.scriptCuts());
		assertEquals(List.of(0, 0, 0, 1, 1, 1), labels.stream().map(StudioTimeline.SourceSpan::cutIndex).toList());
		assertTrue(StudioTimeline.validClips(original.clips(), cuts.size()));
		assertFalse(StudioTimeline.needsRender(original));
		assertTrue(StudioTimeline.captionCues(original, cuts).isEmpty());
		assertEquals(original, StudioTimeline.original(source.sourceCuts()));
		assertEquals(original, StudioTimeline.normalize(original, cuts.size()));
	}

	@Test void usesShotLabelsEvenWithSoundCuesOrLensRangesInTheDescription() {
		var cuts = film(
				"[0-5초] 아침: 1~3초 대사, 8-12mm 렌즈\n[5-15초] 강가: 노을",
				"후반:15~18초 골목 18초에서 30초까지 다리").sourceCuts();
		assertEquals(List.of(120, 360, 432, 720), cuts.stream().map(StudioTimeline.SourceCut::endFrame).toList());
		assertEquals("아침", cuts.getFirst().title());
		assertTrue(cuts.getFirst().scene().contains("1~3초 대사"));
		assertEquals(2, film("0-120초 시작 12-15초 끝", "0-5초 시작 20-30초 끝").sourceCuts().size());
	}

	@Test void acceptsAbsoluteSecondClockAndKeepsUntimedFirstSource() {
		var cuts = film("한 번에 촬영", "15초~22초 길 / 22초~30초 바다").sourceCuts();
		assertEquals(List.of(360, 528, 720), cuts.stream().map(StudioTimeline.SourceCut::endFrame).toList());
		assertEquals("도입", cuts.getFirst().title());
		assertEquals("길", cuts.get(1).title());
	}

	@Test void incompleteOrAmbiguousTimingsDoNotChangeSavedClipIdentity() {
		for (var text : List.of("0~15초 한 컷", "0–3초 도입 4-15초 끝", "0-9초 길 8~15초 바다",
				"2-4초 효과음", "0-4초 시작 4-15초 마무리 1-2초 대사", "0-2초 짧게 2-8초 길게")) {
			var cuts = film(text, "9:16, 24fps").sourceCuts();
			assertEquals(2, cuts.size());
			assertNull(cuts.getFirst().scriptIndex());
			assertEquals(UUID.nameUUIDFromBytes("studio-cut-0".getBytes()), StudioTimeline.original(cuts).clips().getFirst().id());
		}
	}
}
