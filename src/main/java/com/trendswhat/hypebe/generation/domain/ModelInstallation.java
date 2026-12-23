package com.trendswhat.hypebe.generation.domain;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public final class ModelInstallation {
	private ModelInstallation() {}

	public enum State { INSTALLED, READY, LOW, SHORT, UNKNOWN, CONFLICT, NO_RUNNER }
	public enum Phase { VERIFYING, DOWNLOADING, PREPARING, SAVING, STOPPING, DONE, CANCELLED, FAILED }
	public record Volume(String name, long free, long total, boolean virtual) {}
	public record Plan(String id, State state, String revision, Volume volume, long size, long extra,
			long peak, long download, boolean engine) {
		public boolean accepts(Selection request) {
			return id.equals(request.id()) && revision.equals(request.revision()) && extra > 0 && volume != null
					&& (state == State.READY || (state == State.LOW && request.acceptLow()));
		}
	}
	public record Catalog(long reserve, long warn, List<Plan> plans) {}
	public record Selection(@NotNull @Pattern(regexp = "[a-z][a-z0-9-]{0,31}") String id,
			@NotNull @Pattern(regexp = "[0-9a-f]{64}") String revision, boolean acceptLow) {}
	public record Event(Phase phase, Long bytes, Long total, String error) {}
	public record Job(UUID task, String id, Phase phase, long bytes, long total, boolean active, String error) {}
}
