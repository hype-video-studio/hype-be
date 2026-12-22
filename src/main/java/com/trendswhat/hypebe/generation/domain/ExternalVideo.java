package com.trendswhat.hypebe.generation.domain;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Cut;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Quote;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Snapshot;

public final class ExternalVideo {
	public enum Phase {
		READY, SUBMITTING, WAITING, POLLING, PARTIAL, ASSEMBLE, COMPOSING, COMPLETE, FAILED, UNKNOWN, CLOSED;

		public boolean active() { return this != COMPLETE && this != FAILED && this != CLOSED; }
		public boolean locked() { return this == SUBMITTING || this == POLLING || this == COMPOSING; }

		// A read or a local encode can be repeated. A lost paid POST must never be replayed.
		public Phase afterInterruption() {
			return switch (this) {
				case SUBMITTING -> UNKNOWN;
				case POLLING -> WAITING;
				case COMPOSING -> ASSEMBLE;
				default -> this;
			};
		}
	}

	public record Status(UUID id, Phase phase, long version, int finished, String ticket, String error,
			String model, List<Cut> cuts, int usdMillis, String approval,
			@JsonInclude(JsonInclude.Include.NON_NULL) UUID projectId) {}
	public record Menu(Quote quote, Status latest) {}
	public record Job(UUID id, UUID source, Snapshot snapshot, Phase phase, long version, int position,
			String ticket, String error, UUID projectId) {
		public Job(UUID id, UUID source, Snapshot snapshot, Phase phase, long version, int position, String ticket, String error) {
			this(id, source, snapshot, phase, version, position, ticket, error, null);
		}

		public Status view() {
			var approved = snapshot.consent();
			return new Status(id, phase, version, position, ticket, error, approved.model().name(), snapshot.chosen(),
					approved.usdMillis(), approved.revision(), projectId);
		}

		public void verify(long requested, String approval, int price, boolean confirmed) {
			var consent = snapshot.consent();
			if (!confirmed || requested != version || !consent.revision().equals(approval)
					|| price != consent.usdMillis()) throw DomainException.conflict();
		}
	}

	private ExternalVideo() {}
}
