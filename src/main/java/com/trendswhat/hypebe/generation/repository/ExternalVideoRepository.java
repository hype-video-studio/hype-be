package com.trendswhat.hypebe.generation.repository;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Job;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Phase;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Snapshot;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ExternalVideoRepository {
	private final ExternalVideoMapper db;
	private final ObjectMapper json;

	public ExternalVideoRepository(ExternalVideoMapper db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public Job latest(UUID source, long owner) {
		return db.latest(source.toString(), owner)
				.map(rs -> {
					var phase = Phase.valueOf(rs.phase());
					if (rs.stale()) phase = phase.afterInterruption();
					return new Job(UUID.fromString(rs.id()), source,
							json.readValue(rs.snapshot(), Snapshot.class), phase,
							rs.revision(), rs.positionIdx(), rs.ticket(), rs.errorCode(),
							phase == Phase.COMPLETE && rs.attached() ? source : null);
				}).orElse(null);
	}

	public void insert(UUID id, UUID source, Snapshot approval) {
		db.insert(
				id.toString(),
				source.toString(),
				approval.consent().requestId().toString(),
				json.writeValueAsString(approval));
	}

	// Each state change has a single winner. In particular, commit SUBMITTING before
	// sending any data to Google, with no database lock held over the network call.
	public Job move(Job job, long owner, Phase phase, int position, String ticket, String error) {
		int count = db.move(phase.name(), position, ticket, error, job.id().toString(), owner, job.version());
		if (count != 1) throw DomainException.conflict();
		return new Job(job.id(), job.source(), job.snapshot(), phase, job.version() + 1, position, ticket, error);
	}
}
