package com.trendswhat.hypebe.studio.dto;

import java.util.List;

import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import jakarta.validation.constraints.NotBlank;

public final class StudioPhotoDtos {
	private StudioPhotoDtos() {}

	public record PhotoChoiceRequest(@NotBlank String revision) {}
	public record PhotoRetryRequest(@NotBlank String revision, boolean includeCards) {}
	public record PhotoMenu(List<PhotoChoice> choices, String csrf, String timeOfDay,
			String alternativeId, boolean generationAvailable) {}
}
