package com.trendswhat.hypebe.generation.repository;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Job;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Phase;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Snapshot;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ExternalVideoRepository {
	private final JdbcClient db;
	private final ObjectMapper json;

	public ExternalVideoRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public Job latest(UUID source, long owner) {
		return db.sql("""
				SELECT v.*, TIMESTAMPDIFF(SECOND, v.touched_at, CURRENT_TIMESTAMP(6)) > IF(v.phase = 'COMPOSING', 1500, 240) AS stale,
				       EXISTS (SELECT 1 FROM studio_video_version r WHERE r.flow_id = v.source_id AND r.id = v.id) AS attached
				FROM studio_external_video v JOIN flow f ON v.source_id = f.id
				WHERE v.source_id = ? AND f.user_id = ? AND f.deleted_at IS NULL
				ORDER BY v.sequence_id DESC LIMIT 1
				""").params(source.toString(), owner).query((rs, row) -> {
					var phase = Phase.valueOf(rs.getString("phase"));
					if (rs.getBoolean("stale")) phase = phase.afterInterruption();
					return new Job(UUID.fromString(rs.getString("id")), source,
							json.readValue(rs.getString("snapshot"), Snapshot.class), phase,
							rs.getLong("revision"), rs.getInt("position_idx"), rs.getString("ticket"), rs.getString("error_code"),
							phase == Phase.COMPLETE && rs.getBoolean("attached") ? source : null);
				}).optional().orElse(null);
	}

	public void insert(UUID id, UUID source, Snapshot approval) {
		db.sql("""
				INSERT INTO studio_external_video (id, source_id, request_id, snapshot, phase)
				VALUES (?, ?, ?, ?, 'READY')
				""").params(id.toString(), source.toString(), approval.consent().requestId().toString(), json.writeValueAsString(approval)).update();
	}

	// Each state change has a single winner. In particular, commit SUBMITTING before
	// sending any data to Google, with no database lock held over the network call.
	public Job move(Job job, long owner, Phase phase, int position, String ticket, String error) {
		int count = db.sql("""
				UPDATE studio_external_video v JOIN flow f ON f.id = v.source_id
				SET v.phase = :phase, v.position_idx = :position, v.ticket = :ticket, v.error_code = :error,
					v.revision = v.revision + 1, v.touched_at = CURRENT_TIMESTAMP(6)
				WHERE v.id = :id AND f.user_id = :owner AND f.deleted_at IS NULL AND v.revision = :revision
				""").param("phase", phase.name()).param("position", position).param("ticket", ticket)
				.param("error", error).param("id", job.id().toString()).param("owner", owner)
				.param("revision", job.version()).update();
		if (count != 1) throw DomainException.conflict();
		return new Job(job.id(), job.source(), job.snapshot(), phase, job.version() + 1, position, ticket, error);
	}
}
