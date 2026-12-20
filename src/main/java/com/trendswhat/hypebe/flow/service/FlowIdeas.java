package com.trendswhat.hypebe.flow.service;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;

public record FlowIdeas(List<Idea> ideas) {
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
			itinerary = itinerary == null ? List.of() : List.copyOf(itinerary);
		}
	}
	public record Lyrics(String title, String genre, List<String> lines) {
		public Lyrics {
			lines = List.copyOf(lines);
			if (title == null || title.isBlank() || genre == null || genre.isBlank()
					|| lines.size() != 3 || lines.stream().anyMatch(String::isBlank)) {
				throw new IllegalArgumentException("Expected a song with three ten-second sections");
			}
		}
	}

	public FlowIdeas {
		ideas = List.copyOf(ideas);
		if (ideas.size() != 3 || ideas.stream().anyMatch(i -> i.kind() == null || i.title() == null
				|| i.title().isBlank() || i.hook() == null || i.hook().isBlank())
				|| ideas.stream().map(Idea::kind).distinct().count() != 3) {
			throw new IllegalArgumentException("Expected three distinct, complete idea cards");
		}
		ideas = ideas.stream().sorted(java.util.Comparator.comparing(Idea::kind)).toList();
	}
}
