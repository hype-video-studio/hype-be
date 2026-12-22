package com.trendswhat.hypebe.studio.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import static com.trendswhat.hypebe.studio.domain.Studio.MAX_CUTS;
import static com.trendswhat.hypebe.studio.domain.Studio.MIN_CUTS;

public final class ScriptDtos {
	private ScriptDtos() {}

	public record ScriptEdit(@NotBlank String revision, @NotBlank @Size(max = 100) String title,
			@Size(max = 180) String musicStyle,
			@NotNull @Size(min = MIN_CUTS, max = MAX_CUTS) List<@NotNull @Valid CutEdit> cuts) {}

	public record ScriptOrder(@NotBlank String revision, @NotNull @Size(min = MIN_CUTS, max = MAX_CUTS) List<@NotNull @Min(0) Integer> order) {}

	public record CutEdit(@NotBlank @Size(max = 60) String title, @NotBlank @Size(max = 100) String place,
			@NotBlank @Size(max = 350) String scene, @NotBlank @Size(max = 550) String motion,
			@Size(max = 100) String lyric, Boolean continuePrevious) {}
}
