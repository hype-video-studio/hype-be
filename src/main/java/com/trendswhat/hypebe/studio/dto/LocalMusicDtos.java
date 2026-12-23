package com.trendswhat.hypebe.studio.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class LocalMusicDtos {
	private LocalMusicDtos() {}

	public record Request(@NotBlank @Size(max = 24) String style, @NotNull Boolean percussion) {}
	public record Status(UUID id, String style, boolean percussion, String state, long seconds) {}
	public record Menu(boolean installed, int availableMiB, int requiredMiB, Status latest, String csrf) {}
}
