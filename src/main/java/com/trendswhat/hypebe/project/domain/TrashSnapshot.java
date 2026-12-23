package com.trendswhat.hypebe.project.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TrashSnapshot(List<TrashSnapshot.Entry> items, String revision) {
	public record Entry(UUID id, String title, Instant deletedAt, boolean busy) {}

	public boolean canEmpty(String confirmedRevision) {
		return !items.isEmpty() && revision.equals(confirmedRevision) && items.stream().noneMatch(Entry::busy);
	}
}
