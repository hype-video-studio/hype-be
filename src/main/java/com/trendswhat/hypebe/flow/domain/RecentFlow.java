package com.trendswhat.hypebe.flow.domain;

import java.util.UUID;

public record RecentFlow(UUID id, String title, String status, Integer coverCutIndex, java.time.Instant modifiedAt) {
	public RecentFlow(UUID id, String title, String status, Integer coverCutIndex) {
		this(id, title, status, coverCutIndex, null);
	}
}
