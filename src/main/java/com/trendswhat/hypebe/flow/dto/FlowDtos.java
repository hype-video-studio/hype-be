package com.trendswhat.hypebe.flow.dto;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.PlanningThread;
import com.trendswhat.hypebe.flow.domain.RecentFlow;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class FlowDtos {
	private FlowDtos() {}

	public record Prompt(@NotBlank @Size(max = 2000) String prompt, UUID requestId) {}
	public record Name(@NotBlank @Size(max = 100) String name) {}
	public record Revision(@NotBlank @Size(max = 2000) String prompt, @NotBlank @Size(max = 2000) String previous) {}
	public record CreatedFlow(UUID id) {}
	public record RecentFlows(List<RecentFlow> items, boolean hasMore, boolean hasPendingVideo) {}

	public record DisplayFlow(String prompt, List<FlowIdeas.Idea> ideas,
			@JsonInclude(JsonInclude.Include.NON_NULL) Rejection topicIssue,
			@JsonInclude(JsonInclude.Include.NON_NULL) PlanningThread thread) {}

	public record TurnRequest(@NotBlank @Size(max = 2000) String previous,
			@jakarta.validation.constraints.NotNull @Size(max = 2000) String message, @Min(0) int count) {}

	public record MoreIdeas(@Min(1) int knownCount, @NotBlank @Size(max = 2000) String previous) {}

	public record Rejection(String code, @JsonInclude(JsonInclude.Include.NON_NULL) String suggestion) {}
}
