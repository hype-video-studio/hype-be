package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

// Only user-visible evidence belongs here. Never persist raw provider events or reasoning.
public record PlanningThread(List<Turn> turns, String topic, boolean general,
		@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
		Pending pending) {
	public PlanningThread(List<Turn> turns, String topic, boolean general) {
		this(turns, topic, general, null);
	}
	public record Pending(String brief, boolean general, Boolean research) {}
	public record Turn(String message, String answer, List<Step> steps, List<FlowIdeas.Idea> ideas, long elapsedMs) {}
	public record Step(String kind, String label, List<String> details, List<String> sources) {
		public Step(String kind, String label, List<String> details) {
			this(kind, label, details, List.of());
		}
	}

	public static final class Progress {
		final List<Step> steps = new ArrayList<>();
		private final Consumer<Step> sink;

		public Progress(Consumer<Step> sink) { this.sink = sink; }

		void delta(String text) {
			sink.accept(new Step("delta", text, List.of()));
		}

		void add(Step step) {
			steps.add(step);
			sink.accept(step);
		}

		void web(JsonNode item) {
			if (!"completed".equals(item.path("status").asString(""))) return;
			var action = item.path("action");
			var queries = new ArrayList<String>();
			for (var query : action.path("queries")) if (query.isString()) queries.add(query.asString());
			if (queries.isEmpty() && action.path("query").isString()) queries.add(action.get("query").asString());
			var sources = new ArrayList<String>();
			addUrl(sources, action);
			for (var source : action.path("sources")) addUrl(sources, source);
			var label = switch (action.path("type").asString("")) {
				case "open_page" -> "웹페이지 열기";
				case "find_in_page" -> "페이지에서 찾기";
				default -> "웹 검색";
			};
			if (action.path("pattern").isString()) queries.add(action.get("pattern").asString());
			add(new Step("web", label, queries, sources));
		}

		private static void addUrl(List<String> urls, JsonNode node) {
			var url = node.path("url").asString("");
			if (url.startsWith("https://") && url.length() <= 2048 && !urls.contains(url)) urls.add(url);
		}
	}
}
