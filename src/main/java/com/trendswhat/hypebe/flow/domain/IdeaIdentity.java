package com.trendswhat.hypebe.flow.domain;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class IdeaIdentity {
	private IdeaIdentity() {}

	public static String create() {
		return UUID.randomUUID().toString();
	}

	// Old rows reused three labels across appended cards. Both the thread and the
	// saved selection must resolve to the same ID without rewriting either row.
	public static String normalize(String id, String title, String hook) {
		if (id == null || id.isBlank()) throw new IllegalArgumentException("Missing idea ID");
		if (!id.matches("kind[123]")) return id;
		var key = id + "\n" + title + "\n" + hook;
		return "legacy-" + id.charAt(4) + "-" + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
	}

	public static int legacyRoute(String id) {
		if (id.startsWith("legacy-2-")) return 1;
		if (id.startsWith("legacy-3-")) return 2;
		return 0;
	}
}
