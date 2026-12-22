package com.trendswhat.hypebe.studio.domain;

import java.util.ArrayList;
import java.util.List;

import com.trendswhat.hypebe.studio.service.AgnesVideoGenerator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SegmentPlannerTest {
	@Test
	void keepsIndependentAgnesCutsSeparateExceptWhenTheyAreTooShort() {
		var cuts = cuts(3, 3, 4, 4, 4, 4, 4, 4);
		var segments = SegmentPlanner.plan(cuts, 4, 12, 5, true);
		assertEquals(List.of(6, 4, 4, 4, 4, 4, 4), segments.stream().map(Studio.Segment::seconds).toList());
		assertEquals(List.of(2, 1, 1, 1, 1, 1, 1), segments.stream().map(segment -> segment.shots().size()).toList());
		assertEquals(30, segments.stream().mapToInt(Studio.Segment::seconds).sum());
		assertEquals(8, segments.stream().flatMap(segment -> segment.shots().stream())
				.map(Studio.Shot::cutIndex).distinct().count());
		for (var segment : segments) {
			var body = AgnesVideoGenerator.requestBody(segment, cuts);
			assertEquals(segment.shots().stream().map(shot -> cuts.get(shot.cutIndex()).photo().url()).toList(),
					body.get("images"));
			for (int index = 0; index < segment.shots().size(); index++) {
				var shot = segment.shots().get(index);
				var cut = cuts.get(shot.cutIndex());
				assertTrue(body.get("prompt").toString().contains("%d–%d seconds, <Picture %d>. Scene: %s%nMotion: %s"
						.formatted(shot.startSecond(), shot.endSecond(), index + 1, cut.scene(), cut.motion())));
			}
		}
	}

	@Test
	void usesTwoRequestsWhenTheSelectedProviderAllows15Seconds() {
		var cuts = cuts(4, 5, 6, 4, 5, 6);
		continueWithPhoto(cuts, 1, 0, true);
		continueWithPhoto(cuts, 2, 0, true);
		continueWithPhoto(cuts, 4, 3, true);
		continueWithPhoto(cuts, 5, 3, true);
		var segments = SegmentPlanner.plan(cuts, 4, 15, 5, true);
		assertEquals(List.of(15, 15), segments.stream().map(Studio.Segment::renderSeconds).toList());
		assertEquals(List.of(3, 3), segments.stream().map(segment -> segment.shots().size()).toList());
		assertEquals(List.of(new Studio.Shot(0, 0, 4), new Studio.Shot(1, 4, 9), new Studio.Shot(2, 9, 15)),
				segments.getFirst().shots());
		assertEquals(List.of(new Studio.Shot(3, 0, 4), new Studio.Shot(4, 4, 9), new Studio.Shot(5, 9, 15)),
				segments.getLast().shots());
	}

	@Test
	void groupsLinkedShotsWithoutAddingAnIndependentShotThatSharesTheSamePhoto() {
		var cuts = cuts(6, 6, 6, 6, 6);
		continueWithPhoto(cuts, 1, 0, true);
		continueWithPhoto(cuts, 2, 0, false);
		var segments = SegmentPlanner.plan(cuts, 4, 12, 5, true);
		assertEquals(List.of(12, 6, 6, 6), segments.stream().map(Studio.Segment::seconds).toList());
		var linked = segments.getFirst();
		assertEquals(List.of(0, 1), linked.shots().stream().map(Studio.Shot::cutIndex).toList());
		assertTrue(AgnesVideoGenerator.requestBody(linked, cuts).get("prompt").toString()
				.contains("Carry the preceding shot's movement into this shot."));
	}

	@Test
	void keepsDifferentPlacesAsIndependentSeedanceRequestsEvenWhenTheDraftAsksToContinue() {
		var cuts = cuts(5, 5, 5, 5, 5, 5);
		var next = cuts.get(1);
		cuts.set(1, new Studio.Cut(next.title(), next.place(), next.scene(), next.motion(), next.lyric(),
				next.photo(), next.startSecond(), next.endSecond(), true));
		var segments = SegmentPlanner.plan(cuts, 2, 12, 1, true);
		assertEquals(List.of(5, 5, 5, 5, 5, 5), segments.stream().map(Studio.Segment::seconds).toList());
		assertTrue(segments.stream().allMatch(segment -> segment.shots().size() == 1));
	}

	@Test
	void splitsAtValidSecondsWhenShotOrReferenceLimitsPreventWholeCuts() {
		var cuts = cuts(2, 2, 2, 2, 2, 2, 12, 6);
		var agnes = SegmentPlanner.plan(cuts, 4, 12, 5, true);
		assertEquals(5, agnes.size());
		assertTrue(agnes.stream().allMatch(segment -> segment.seconds() >= 4
				&& segment.seconds() <= 12 && segment.shots().size() <= 5));
		var ltx = SegmentPlanner.plan(cuts, 1, 8, 1, false);
		assertEquals(9, ltx.size());
		assertEquals(30, ltx.stream().mapToInt(Studio.Segment::seconds).sum());
	}

	private static void continueWithPhoto(List<Studio.Cut> cuts, int index, int source, boolean continues) {
		var cut = cuts.get(index);
		var anchor = cuts.get(source);
		cuts.set(index, new Studio.Cut(cut.title(), anchor.place(), cut.scene(), cut.motion(), cut.lyric(),
				anchor.photo(), cut.startSecond(), cut.endSecond(), continues));
	}

	@Test
	void keepsSixContinuousShotsTogetherWhenTheyReuseOnePhoto() {
		var cuts = new ArrayList<>(cuts(2, 2, 2, 2, 2, 2, 12, 6));
		var photo = cuts.getFirst().photo();
		for (int i = 0; i < 6; i++) {
			var cut = cuts.get(i);
			cuts.set(i, new Studio.Cut(cut.title(), "월정교", cut.scene(), cut.motion(),
					null, photo, cut.startSecond(), cut.endSecond(), i > 0));
		}
		var segments = SegmentPlanner.plan(cuts, 4, 12, 5, true);
		assertEquals(List.of(12, 12, 6), segments.stream().map(Studio.Segment::seconds).toList());
		assertEquals(6, segments.getFirst().shots().size());
	}

	private static List<Studio.Cut> cuts(int... durations) {
		var cuts = new ArrayList<Studio.Cut>();
		int start = 0;
		for (int duration : durations) {
			int end = start + duration;
			String place = "place " + cuts.size();
			var photo = new Studio.Photo("https://example.com/photo-" + cuts.size(), "", "", "");
			cuts.add(new Studio.Cut(place, place, "edited scene " + cuts.size(), "edited motion " + cuts.size(), null,
					photo, start, end, false));
			start = end;
		}
		return cuts;
	}
}
