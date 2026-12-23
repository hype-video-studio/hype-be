package com.trendswhat.hypebe.flow.domain;

import java.util.List;
import java.util.Map;

public record TravelDestination(String name, List<String> stops, List<String> anchors, List<TravelTheme> themes, Map<String, String> categories) {
	public boolean matches(TravelTheme theme, String name) { return theme.matches(name, categories.get(name)); }

	public enum Issue { DESTINATION, DINING, CAFE, BUSINESS, NO_MATCH }
	public static final class Required extends RuntimeException {
		public final Issue issue;
		public final String suggestion;

		public Required() { this(Issue.DESTINATION, null); }
		public Required(Issue issue, String suggestion) {
			this.issue = issue;
			this.suggestion = suggestion;
		}
	}
}
