package com.trendswhat.hypebe.project.dto;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public final class ProjectTrashDtos {
	private ProjectTrashDtos() {}

	public record Selection(@NotEmpty List<@NotNull UUID> ids) {}
	public record Approval(@AssertTrue boolean confirmed, @NotNull @Pattern(regexp = "[0-9a-f]{64}") String revision) {}
	public record Result(int count, int mediaCleanupFailed) {}
}
