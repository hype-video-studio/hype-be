package com.trendswhat.hypebe.studio.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

public final class StudioRedo {
	private StudioRedo() {}

	public static List<Studio.Asset> videoAssets(Studio.Version base) {
		return base.assets().stream().filter(asset -> asset.segment() != null).toList();
	}

	public static List<Studio.Segment> full(Studio.Version base, MediaGenerator model) {
		try {
			return SegmentPlanner.plan(base.script().cuts(), model.minimumSeconds(), model.maximumSeconds(),
					model.maximumReferences(), model.reusesImageReferences());
		} catch (IllegalArgumentException incompatible) {
			return List.of();
		}
	}

	public static List<Studio.ClipRedo> clips(Studio.Version base, MediaGenerator model) {
		var video = videoAssets(base);
		var cuts = base.script().cuts();
		var result = new ArrayList<Studio.ClipRedo>();
		for (int index = 0; index < video.size(); index++) {
			int first = index;
			int last = index;
			while (first > 0 && linkedAt(cuts, video.get(first).segment().startSecond())) first--;
			while (last + 1 < video.size() && linkedAt(cuts, video.get(last).segment().endSecond())) last++;
			var segmentIndices = IntStream.rangeClosed(first, last).boxed().toList();
			boolean compatible = true;
			for (int i = 0; i < video.size(); i++) {
				var asset = video.get(i);
				if (segmentIndices.contains(i) ? !fits(asset.segment(), cuts, model)
						: asset.status() != Studio.AssetStatus.READY || !model.id().equals(asset.provider())
						  || asset.remoteId() == null || asset.contentHash() == null) {
					compatible = false;
					break;
				}
			}
			if (!compatible) continue;
			var segments = segmentIndices.stream().map(i -> video.get(i).segment()).toList();
			var affectedCuts = segments.stream().flatMap(segment -> segment.shots().stream())
					.map(Studio.Shot::cutIndex).distinct().sorted().toList();
			result.add(new Studio.ClipRedo(index, segmentIndices, affectedCuts, Studio.VideoWork.of(segments, model)));
		}
		return List.copyOf(result);
	}

	private static boolean fits(Studio.Segment segment, List<Studio.Cut> cuts, MediaGenerator model) {
		if (segment.renderSeconds() < model.minimumSeconds() || segment.renderSeconds() > model.maximumSeconds()) {
			return false;
		}
		var images = segment.shots().stream().map(shot -> cuts.get(shot.cutIndex()).photo().url());
		return (model.reusesImageReferences() ? images.distinct() : images).count() <= model.maximumReferences();
	}

	public static boolean linkedAt(List<Studio.Cut> cuts, int second) {
		for (int i = 0; i < cuts.size(); i++) {
			var cut = cuts.get(i);
			if (cut.startSecond() < second && second < cut.endSecond()) return true;
			if (cut.startSecond() == second) return i > 0 && cut.continuesFrom(cuts.get(i - 1));
		}
		return false;
	}
}
