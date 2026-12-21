package com.trendswhat.hypebe.flow.service;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import com.fasterxml.jackson.annotation.JsonInclude;

public record FlowIdeas(List<Idea> ideas) {
	public static final int MAX_IDEAS = 8;
	// Applied both to new model output and to previously stored JSON.
	private static final String LINK = "\\[[^\\]\\r\\n]*\\]\\(https?://[^\\s)]+\\)"
			+ "|<?https?://[^\\s)<>]+>?|\\x{E200}cite[^\\x{E201}]*\\x{E201}";
	private static final Pattern CITATION = Pattern.compile(
			"\\(\\s*(?:" + LINK + ")\\s*\\)|" + LINK, Pattern.CASE_INSENSITIVE);

	private static String cardText(String value) {
		if (value == null || !CITATION.matcher(value).find()) return value;
		return CITATION.matcher(value).replaceAll("").replaceAll(" {2,}", " ").strip();
	}

	public enum Kind { kind1, kind2, kind3 }
	public record Shot(String scene, String motion) {}
	public record Treatment(String style, String transition, String reason, List<String> choices,
			Map<String, Long> photos, boolean placeholders,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Shot> shots,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) List<Shot> sequence) {
		public Treatment(String style, String transition, String reason, List<String> choices,
				Map<String, Long> photos, boolean placeholders) {
			this(style, transition, reason, choices, photos, placeholders, Map.of());
		}
		public Treatment(String style, String transition, String reason, List<String> choices,
				Map<String, Long> photos, boolean placeholders, Map<String, Shot> shots) {
			this(style, transition, reason, choices, photos, placeholders, shots, List.of());
		}
		public Treatment {
			shots = shots == null ? Map.of() : Map.copyOf(shots);
			sequence = sequence == null ? List.of() : List.copyOf(sequence);
		}
	}
	public record Idea(Kind kind, String topic, String title, String hook, Lyrics lyrics, List<String> itinerary,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			Treatment treatment) {
		public Idea(Kind kind, String topic, String title, String hook, Lyrics lyrics, List<String> itinerary) {
			this(kind, topic, title, hook, lyrics, itinerary, null);
		}

		public Idea(Kind kind, String topic, String title, String hook, Lyrics lyrics) {
			this(kind, topic, title, hook, lyrics, List.of());
		}

		public Idea {
			topic = cardText(topic);
			title = cardText(title);
			hook = cardText(hook);
			itinerary = itinerary == null ? List.of() : List.copyOf(itinerary);
		}
	}
	public record Lyrics(String title, String genre, List<String> lines) {
		public Lyrics {
			title = cardText(title);
			genre = cardText(genre);
			lines = lines.stream().map(FlowIdeas::cardText).toList();
			if (title == null || title.isBlank() || genre == null || genre.isBlank()
					|| lines.size() != 3 || lines.stream().anyMatch(String::isBlank)) {
				throw new IllegalArgumentException("Expected a song with three ten-second sections");
			}
		}
	}

	public FlowIdeas {
		ideas = List.copyOf(ideas);
		if (ideas.size() < 3 || ideas.size() > MAX_IDEAS || ideas.stream().anyMatch(i -> i.kind() == null || i.title() == null
				|| i.title().isBlank() || i.hook() == null || i.hook().isBlank())
				|| ideas.stream().limit(3).map(Idea::kind).distinct().count() != 3) {
			throw new IllegalArgumentException("Expected three initial idea cards and complete recommendations");
		}
		// Older rows and provider replies can list the original three in a different order.
		// Appended cards always retain their insertion order, even when they reuse an icon.
		ideas = java.util.stream.Stream.concat(ideas.stream().limit(3).sorted(java.util.Comparator.comparing(Idea::kind)),
				ideas.stream().skip(3)).toList();
	}
}
