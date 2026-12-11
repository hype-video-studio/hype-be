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
		var first = new StudioTimeline.Clip(original.get(0).id(), 0, 0, 100, null, null);
		var second = new StudioTimeline.Clip(original.get(1).id(), 1, 100, 216, null, null);
		assertTrue(StudioTimeline.validClips(List.of(first, second, original.get(2), original.get(3)), cuts.size()));
		var gap = new StudioTimeline.Clip(UUID.randomUUID(), 1, 101, 216, null, null);
		assertFalse(StudioTimeline.validClips(List.of(first, gap, original.get(2), original.get(3)), cuts.size()));
		assertFalse(StudioTimeline.validClips(List.of(first, original.get(1), original.get(2), original.get(3)), cuts.size()));
	}

	@Test
	void requiresAPreviewForPictureFadesAndLeavesVisibleFrames() {
		var original = StudioTimeline.original(cuts).clips();
		var first = original.getFirst();
		var faded = new StudioTimeline.Clip(first.id(), first.cutIndex(), 0, 96, 24, 12);
		var valid = List.of(faded, original.get(1), original.get(2), original.get(3));
		assertTrue(StudioTimeline.validClips(valid, cuts.size()));
		assertTrue(StudioTimeline.isSourceOrder(valid));
		assertTrue(StudioTimeline.needsRender(valid));
		var fullFade = new StudioTimeline.Clip(first.id(), first.cutIndex(), 0, 96, 48, 48);
		assertFalse(StudioTimeline.validClips(List.of(fullFade, original.get(1), original.get(2), original.get(3)), cuts.size()));
	}

	@Test
	void movesStoryboardPhotosAndPreservesOnlyLinksWithTheSamePredecessor() {
		var photo = new Studio.Photo("https://example.com/photo", "https://example.com", "Credit", "CC BY");
		var one = new Studio.Cut("One", "Place A", "Scene A", "Move", null, photo, 0, 5, false);
		var two = new Studio.Cut("Two", "Place B", "Scene B", "Move", "Lyric", photo, 5, 15, true);
		var three = new Studio.Cut("Three", "Place C", "Scene C", "Move", null, null, 15, 30, true);
		var script = new Studio.Script("Film", "Piano", List.of(one, two, three));
		var moved = script.reorder(List.of(2, 0, 1)).cuts();
		assertEquals(List.of(0, 15, 20), moved.stream().map(Studio.Cut::startSecond).toList());
		assertEquals(30, moved.getLast().endSecond());
		assertEquals(photo, moved.get(1).photo());
		assertEquals("Lyric", moved.getLast().lyric());
		assertFalse(moved.getFirst().continuePrevious());
		assertTrue(moved.getLast().continuePrevious());
		assertThrows(IllegalArgumentException.class, () -> script.reorder(List.of(0, 0, 1)));
	}

	@Test
	void captionsFollowFrameBoundariesAndCombineIdenticalFragments() {
		var original = StudioTimeline.original(cuts).clips();
		var first = new StudioTimeline.Clip(UUID.randomUUID(), 1, 96, 97, null, null);
		var rest = new StudioTimeline.Clip(UUID.randomUUID(), 1, 97, 216, null, null);
		var vtt = StudioTimeline.captions(List.of(first, rest, original.get(0), original.get(2), original.get(3)), cuts);
		assertTrue(vtt.contains("00:00:00.000 --> 00:00:05.000\n2"));
		assertTrue(vtt.contains("00:00:05.000 --> 00:00:09.000\n1"));
	}

	@Test
	void aRolledOrRelabelledSliceCannotChangeSourceCaptionProvenance() {
		var original = StudioTimeline.original(cuts).clips();
		var rolled = new StudioTimeline.Clip(original.getFirst().id(), 2, 0, 104, null, null);
		var next = new StudioTimeline.Clip(original.get(1).id(), 1, 104, 216, null, null);
		var vtt = StudioTimeline.captions(List.of(rolled, next, original.get(2), original.get(3)), cuts);
		assertTrue(vtt.contains("00:00:00.000 --> 00:00:04.000\n1"));
		assertTrue(vtt.contains("00:00:04.000 --> 00:00:09.000\n2"));
	}

	@Test
	void turningOffTheCaptionTrackKeepsSavedCuesAndOmitsBothManualAndAutomaticCaptions() {
		var original = StudioTimeline.original(cuts);
		var manual = List.of(new StudioTimeline.Caption(12, 35, "직접 편집"));
		var muted = StudioTimeline.normalize(new StudioTimeline.Arrangement(0, original.clips(), List.of(),
				manual, List.of(), false), cuts.size());
		var restored = new StudioTimeline.Arrangement(1, muted.clips(), muted.markers(), muted.captions(), muted.visuals(), true);
		var mutedAuto = new StudioTimeline.Arrangement(0, original.clips(), List.of(), null, List.of(), false);

		assertEquals(manual, muted.captions());
		assertTrue(StudioTimeline.captionCues(muted, cuts).isEmpty());
		assertTrue(StudioTimeline.captionCues(mutedAuto, cuts).isEmpty());
		assertEquals(manual, StudioTimeline.captionCues(restored, cuts));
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
