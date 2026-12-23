package com.trendswhat.hypebe.flow.domain;

import java.util.List;

public record Flow(String prompt, List<FlowIdeas.Idea> ideas, PlanningThread thread) {
	public Flow(String prompt, List<FlowIdeas.Idea> ideas) { this(prompt, ideas, null); }
}
