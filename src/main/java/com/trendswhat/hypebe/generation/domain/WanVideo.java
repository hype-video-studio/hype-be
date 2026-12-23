package com.trendswhat.hypebe.generation.domain;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;

public final class WanVideo {
	private WanVideo() {}

	public record Scene(int index, String title, int seconds, boolean available) {}
	public record Direction(Integer index, String motion) {}
	public record Selection(UUID requestId, String revision, WanDevice.Profile profile, List<Integer> cuts, String motion,
			Boolean enhance, List<Direction> directions, Boolean stabilize, Integer areaTop) {
		private static boolean valid(String text) {
			return text != null && !text.isBlank() && text.length() <= 400;
		}

		public String motionAt(int index) {
			int position = cuts.indexOf(index);
			if (position < 0) throw new IllegalArgumentException("Shot not selected");
			return (directions == null ? motion : directions.get(position).motion()).strip();
		}

		public void verify(Studio.Job original) {
			if (requestId == null || profile == null || cuts == null || cuts.isEmpty()
					|| cuts.size() > Studio.MAX_CUTS) throw new DomainException(DomainException.Reason.INVALID_SELECTION);
			if (Boolean.TRUE.equals(stabilize) && !Boolean.TRUE.equals(enhance))
				throw new DomainException(DomainException.Reason.INVALID_SELECTION);
			if (profile == WanDevice.Profile.STAGED_FHD_AREA && areaTop == null)
				throw new DomainException(DomainException.Reason.INVALID_SELECTION);
			if (areaTop != null && (!MotionArea.valid(areaTop) || cuts.size() != 1 ||
					!Boolean.TRUE.equals(enhance) || Boolean.TRUE.equals(stabilize) ||
					(profile != WanDevice.Profile.STAGED && profile != WanDevice.Profile.CINEMA &&
							profile != WanDevice.Profile.STAGED_FHD_AREA)))
				throw new DomainException(DomainException.Reason.INVALID_SELECTION);
			if (directions == null) {
				if (!valid(motion)) throw new DomainException(DomainException.Reason.INVALID_SELECTION);
			} else {
				if (motion != null || directions.size() != cuts.size()) throw new DomainException(DomainException.Reason.INVALID_SELECTION);
				for (int i = 0; i < cuts.size(); i++) {
					var direction = directions.get(i);
					if (direction == null || direction.index() == null || !direction.index().equals(cuts.get(i))
							|| !valid(direction.motion())) throw new DomainException(DomainException.Reason.INVALID_SELECTION);
				}
			}
			if (!original.generationRevision().equals(revision)) throw DomainException.conflict();
			int last = -1;
			for (Integer i : cuts) {
				if (i == null || i <= last || i >= original.script().cuts().size() ||
						original.script().cuts().get(i).photo().titleCard()) throw DomainException.conflict();
				last = i;
			}
		}
	}

	public record ShotTime(int index, long generationMillis, long finishingMillis, boolean enhanced, boolean stabilized) {
		public static ShotTime stop(int index, long start, long generated, boolean enhanced, boolean stabilized) {
			return new ShotTime(index, TimeUnit.NANOSECONDS.toMillis(generated - start),
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - generated), enhanced, stabilized);
		}
	}
	public record Status(UUID id, UUID requestId, WanDevice.Profile profile, String phase, int finished,
			List<Integer> cuts, long started, boolean active, boolean enhancementRequested, int enhanced,
			Long elapsedMillis, List<ShotTime> shotTimes, boolean stabilizationRequested, Integer areaTop,
			@JsonInclude(JsonInclude.Include.NON_NULL) UUID projectId) {}
}
