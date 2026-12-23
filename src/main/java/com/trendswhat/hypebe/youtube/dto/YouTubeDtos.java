package com.trendswhat.hypebe.youtube.dto;

import java.util.UUID;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class YouTubeDtos {
	private YouTubeDtos() {}

	public record Channel(String channel, String csrf) {}
	public record Request(@NotNull @Min(0) Long revision, UUID pictureVersion, @NotNull @Min(0) Long timelineRevision,
			@NotNull Boolean burnCaptions, @NotBlank @Size(max = 300) String title, @Size(max = 2500) String instruction) {}
	public record Suggestion(UUID proposalId, String channel, String title, String description, String reason) {}
	public record Approval(@NotNull UUID proposalId, @AssertTrue boolean approved,
			@NotBlank @Size(max = 100) @Pattern(regexp = "[^<>]+") String title,
			@NotNull @Size(max = 5000) @Pattern(regexp = "[^<>]*") String description,
			@NotNull @Pattern(regexp = "private|unlisted|public") String privacyStatus,
			@NotNull Boolean madeForKids, @NotNull Boolean containsSyntheticMedia) {}
	public record Uploaded(String videoId, String url) {}
}
