package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Optional;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import tools.jackson.databind.json.JsonMapper;
import java.util.UUID;

import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FlowRepository {

	private final JdbcClient db;

	private final JsonMapper json;

	FlowRepository(JdbcClient db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public void insert(UUID id, String prompt, long ownerId) {
		db.sql("INSERT INTO flow (id, prompt, user_id) VALUES (?, ?, ?)")
				.params(id.toString(), prompt, ownerId)
				.update();
	}

	public record Flow(String prompt, List<FlowIdeas.Idea> ideas) {}

	public Optional<Flow> findByIdAndOwner(UUID id, long ownerId) {
		return read(id, ownerId, false);
	}

	public Optional<Flow> lockForGeneration(UUID id, long ownerId) {
		try {
			return read(id, ownerId, true);
		} catch (UncategorizedSQLException error) {
			// MySQL reports NOWAIT conflicts with vendor code 3572 and generic SQLSTATE HY000.
			if (error.getSQLException().getErrorCode() == 3572) {
				throw new CannotAcquireLockException("Flow generation is already in progress", error);
			}
			throw error;
		}
	}

	private Optional<Flow> read(UUID id, long ownerId, boolean lock) {
		return db.sql("SELECT prompt, ideas FROM flow WHERE id = ? AND user_id = ?" + (lock ? " FOR UPDATE NOWAIT" : ""))
				.params(id.toString(), ownerId)
				.query((rs, row) -> {
					String stored = rs.getString("ideas");
					return new Flow(rs.getString("prompt"), stored == null ? null : json.readValue(stored, FlowIdeas.class).ideas());
				}).optional();
	}

	public void saveIdeas(UUID id, long ownerId, FlowIdeas result) {
		db.sql("UPDATE flow SET ideas = ? WHERE id = ? AND user_id = ?")
				.params(json.writeValueAsString(result), id.toString(), ownerId).update();
	}
}
