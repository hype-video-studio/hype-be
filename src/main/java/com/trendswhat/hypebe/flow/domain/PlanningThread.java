package com.trendswhat.hypebe.flow.domain;

import java.util.List;

// Only user-visible evidence belongs here. Never persist raw provider events or reasoning.
public record PlanningThread(List<Turn> turns, String topic, boolean general,
		@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
		Pending pending) {
	public PlanningThread(List<Turn> turns, String topic, boolean general) {
		this(turns, topic, general, null);
	}
	public record Pending(String brief, boolean general, Boolean research, Boolean restyle) {}
	public record Turn(String message, String answer, List<Step> steps, List<FlowIdeas.Idea> ideas, long elapsedMs) {}
	public record Step(String kind, String label, List<String> details, List<String> sources) {
		public Step(String kind, String label, List<String> details) {
			this(kind, label, details, List.of());
		}
	}
}
