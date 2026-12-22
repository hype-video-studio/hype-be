package com.trendswhat.hypebe.studio.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public final class SegmentPlanner {
	public static List<Integer> durations(List<Studio.DraftCut> cuts) {
		var weights = cuts.stream().mapToInt(cut -> cut.seconds() == null ? 1 : Math.clamp(cut.seconds(), 2, 30)).toArray();
		int totalWeight = Arrays.stream(weights).sum();
		if (totalWeight == Studio.TOTAL_SECONDS && Arrays.stream(weights).allMatch(value -> value >= 2)) {
			return Arrays.stream(weights).boxed().toList();
		}
		int available = Studio.TOTAL_SECONDS - 2 * cuts.size();
		int[] sizes = new int[weights.length];
		int remaining = available;
		for (int i = 0; i < weights.length; i++) {
			int share = available * weights[i] / totalWeight;
			sizes[i] = 2 + share;
			remaining -= share;
		}
		var order = new ArrayList<Integer>();
		for (int i = 0; i < weights.length; i++) order.add(i);
		order.sort(java.util.Comparator.comparingInt((Integer index) -> available * weights[index] % totalWeight).reversed());
		for (int i = 0; i < remaining; i++) sizes[order.get(i)]++;
		return Arrays.stream(sizes).boxed().toList();
	}

	public static List<Studio.Segment> plan(List<Studio.Cut> cuts, int minimum, int maximum, int maxReferences,
			boolean reusesImageReferences) {
		int end = Studio.TOTAL_SECONDS;
		var best = new Candidate[end + 1];
		best[end] = new Candidate(List.of(), 0, 0, 0);
		var boundaries = boundaries(cuts);
		for (int start = end - 1; start >= 0; start--) {
			for (int next = Math.min(end, start + maximum); next - start >= minimum; next--) {
				var suffix = best[next];
				if (suffix == null) continue;
				var shots = shots(cuts, start, next);
				long references = reusesImageReferences
						? shots.stream().map(shot -> cuts.get(shot.cutIndex()).photo().url()).distinct().count()
						: shots.size();
				if (references == 0 || references > maxReferences) continue;
				int length = next - start;
				var segment = new Studio.Segment(start, next, length, shots);
				var segments = new ArrayList<Studio.Segment>();
				segments.add(segment);
				segments.addAll(suffix.segments());
				var boundary = boundaries[next];
				int grouped = suffix.groupedIndependentCuts();
				for (int second = start + 1; second < next; second++) {
					if (boundaries[second] == Boundary.INDEPENDENT) grouped++;
				}
				var candidate = new Candidate(segments,
						grouped,
						suffix.splitCuts() + (boundary == Boundary.INSIDE_CUT ? 1 : 0),
						suffix.brokenLinks() + (boundary == Boundary.MOTION_LINK ? 1 : 0));
				if (best[start] == null || PREFERENCE.compare(candidate, best[start]) < 0) best[start] = candidate;
			}
		}
		if (best[0] == null) throw new IllegalArgumentException("No feasible video segmentation");
		return List.copyOf(best[0].segments());
	}

	private static List<Studio.Shot> shots(List<Studio.Cut> cuts, int start, int end) {
		var shots = new ArrayList<Studio.Shot>();
		for (int i = 0; i < cuts.size(); i++) {
			var cut = cuts.get(i);
			int from = Math.max(start, cut.startSecond());
			int to = Math.min(end, cut.endSecond());
			if (from < to) shots.add(new Studio.Shot(i, from - start, to - start));
		}
		return shots;
	}

	private static Boundary[] boundaries(List<Studio.Cut> cuts) {
		var boundaries = new Boundary[Studio.TOTAL_SECONDS + 1];
		Arrays.fill(boundaries, Boundary.INDEPENDENT);
		for (int i = 0; i < cuts.size(); i++) {
			var cut = cuts.get(i);
			Arrays.fill(boundaries, cut.startSecond() + 1, cut.endSecond(), Boundary.INSIDE_CUT);
			if (i + 1 < cuts.size() && cuts.get(i + 1).continuesFrom(cut)) {
				boundaries[cut.endSecond()] = Boundary.MOTION_LINK;
			}
		}
		return boundaries;
	}

	private enum Boundary { INDEPENDENT, MOTION_LINK, INSIDE_CUT }

	private record Candidate(List<Studio.Segment> segments, int groupedIndependentCuts, int splitCuts, int brokenLinks) {}

	private static final Comparator<Candidate> PREFERENCE = Comparator
			.comparingInt(Candidate::groupedIndependentCuts)
			.thenComparingInt(Candidate::splitCuts)
			.thenComparingInt(Candidate::brokenLinks)
			.thenComparingInt(candidate -> candidate.segments().size());

	private SegmentPlanner() {}
}
