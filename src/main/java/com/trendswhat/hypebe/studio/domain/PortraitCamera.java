package com.trendswhat.hypebe.studio.domain;

import java.util.List;

import com.trendswhat.hypebe.common.DomainException;

/** A bounded portrait crop. Position is the percentage of available horizontal or vertical travel. */
public final class PortraitCamera {
	private PortraitCamera() {}

	public enum Move { STILL, PUSH, PULL, LEFT, RIGHT }

	public record View(Integer index, Integer position, Move move) {
		public boolean valid() {
			return index != null && index >= 0 && position != null && position >= 0 && position <= 100 && move != null;
		}
	}

	public static boolean available(Studio.Photo photo) {
		return photo != null && !photo.titleCard();
	}

	public static void verify(Studio.Job job, String revision, List<View> views) {
		if (!job.generationRevision().equals(revision)) throw DomainException.conflict();
		var cuts = job.script().cuts();
		if (views == null || views.isEmpty() || views.size() > cuts.size())
			throw DomainException.invalid();
		int last = -1;
		for (var view : views) {
			if (view == null || !view.valid() || view.index() <= last || view.index() >= cuts.size()
					|| !available(cuts.get(view.index()).photo()))
				throw DomainException.invalid();
			last = view.index();
		}
	}
}
