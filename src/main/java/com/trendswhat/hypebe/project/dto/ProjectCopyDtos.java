package com.trendswhat.hypebe.project.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class ProjectCopyDtos {
	private ProjectCopyDtos() {}

	public record Name(@NotBlank @Size(max=100) String name, @Size(min=64,max=64) String exportRevision,
			@Size(min=64,max=64) String storyboardRevision) {}
	public record Copy(UUID id) {}
}
