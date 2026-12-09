package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StudioTimelineTest {
	private final List<StudioTimeline.SourceCut> cuts = List.of(
			new StudioTimeline.SourceCut("첫 컷", "1", 0, 96),
			new StudioTimeline.SourceCut("둘째 컷", "2", 96, 216),
			new StudioTimeline.SourceCut("셋째 컷", "3", 216, 360),
			new StudioTimeline.SourceCut("넷째 컷", "4", 360, 720));

	@Test
	void usesTheSameSourceFramesWhenTheCutsOfA15SecondRequestMove() {
		var original = StudioTimeline.original(cuts);
		assertEquals(original, StudioTimeline.original(cuts));
		var draft = original.clips();
		var moved = List.of(draft.get(2), draft.get(0), draft.get(1), draft.get(3));
		assertTrue(StudioTimeline.validClips(moved, cuts.size()));
		assertFalse(StudioTimeline.isSourceOrder(moved));
		assertTrue(StudioTimeline.isSourceOrder(draft));
	}

	@Test
	void allowsSharedBoundaryCorrectionsButRejectsMissingOrDuplicateFrames() {
		var original = StudioTimeline.original(cuts).clips();
		var first = new StudioTimeline.Clip(original.get(0).id(), 0, 0, 100);
		var second = new StudioTimeline.Clip(original.get(1).id(), 1, 100, 216);
		assertTrue(StudioTimeline.validClips(List.of(first, second, original.get(2), original.get(3)), cuts.size()));
		var gap = new StudioTimeline.Clip(UUID.randomUUID(), 1, 101, 216);
		assertFalse(StudioTimeline.validClips(List.of(first, gap, original.get(2), original.get(3)), cuts.size()));
		assertFalse(StudioTimeline.validClips(List.of(first, original.get(1), original.get(2), original.get(3)), cuts.size()));
	}

	@Test
	void normalizesMarkersAndRejectsTwoAtTheSameFrame() {
		var original = StudioTimeline.original(cuts);
		var markers = List.of(new StudioTimeline.Marker(5, " 다음 컷 "), new StudioTimeline.Marker(0, "시작"));
		var normalized = StudioTimeline.normalize(new StudioTimeline.Arrangement(3, original.clips(), markers), cuts.size());
		assertEquals(List.of(new StudioTimeline.Marker(0, "시작"), new StudioTimeline.Marker(5, "다음 컷")), normalized.markers());
		var duplicate = new StudioTimeline.Arrangement(3, original.clips(), List.of(markers.getFirst(), markers.getFirst()));
		assertThrows(IllegalArgumentException.class, () -> StudioTimeline.normalize(duplicate, cuts.size()));
	}
}
