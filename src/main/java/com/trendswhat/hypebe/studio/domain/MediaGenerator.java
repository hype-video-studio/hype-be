package com.trendswhat.hypebe.studio.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface MediaGenerator extends GenerationProvider {
	int minimumSeconds();
	int maximumSeconds();
	int maximumReferences();
	default boolean reusesImageReferences() { return false; }
	default boolean canUseLocalPhotos() { return true; }
	default BigDecimal estimateUsd(int renderSeconds) { return null; }
	String submitSegment(UUID flow, Studio.Segment segment, List<Studio.Cut> cuts);
	class QueueFull extends RuntimeException {
		private final int retryAfterSeconds;

		public QueueFull(int retryAfterSeconds) { this.retryAfterSeconds = retryAfterSeconds; }
		public int retryAfterSeconds() { return retryAfterSeconds; }
	}

	class Rejected extends RuntimeException {
		public Rejected() { super("The media provider rejected the request"); }
	}

	class TaskFailed extends RuntimeException {}

	class QuotaExhausted extends TaskFailed {}
}
