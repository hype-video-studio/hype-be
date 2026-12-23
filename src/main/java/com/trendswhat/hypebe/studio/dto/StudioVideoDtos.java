package com.trendswhat.hypebe.studio.dto;

import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public final class StudioVideoDtos {
	private StudioVideoDtos() {}

	public record VideoRequest(boolean confirmed, String revision) {}
	public record RecoveryRequest(boolean providerConfirmedMissing, String revision) {}
	public record RedoRequest(@NotNull UUID requestId, UUID published, UUID previousAttempt, @NotBlank String provider,
			@Min(0) Integer clipIndex, @Min(1) int requests) {}
}
