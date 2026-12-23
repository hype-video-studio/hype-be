package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.PlanningThread;
import com.trendswhat.hypebe.flow.domain.RecentFlow;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class FlowRepository {
	private final FlowMapper db;

	private final JsonMapper json;

	FlowRepository(FlowMapper db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public void insert(UUID id, String prompt, long ownerId) {
		db.insert(id.toString(), prompt, ownerId);
	}

	@Transactional
	public UUID insertOnce(UUID id, String prompt, long ownerId, UUID requestId) {
		// The unique key serializes retries. Read the winning ID even if another request inserted it.
		var key = requestId.toString();
		db.insertOnce(id.toString(), prompt, ownerId, key);
		return db.findCreation(ownerId, key, prompt).map(UUID::fromString).orElseThrow(DomainException::conflict);
	}

	public List<RecentFlow> findRecentByOwner(long ownerId, int limit, long offset) {
		return projects(ownerId, limit, offset, false, "");
	}

	public List<RecentFlow> projects(long ownerId, int limit, long offset, boolean trash, String keyword) {
		return db.projects(ownerId, trash, keyword, limit, offset).stream()
				.map(row -> new RecentFlow(UUID.fromString(row.id()),
						row.title(), row.status(), row.coverCutIndex(), row.modifiedAt().toInstant())).toList();
	}

	public boolean hasPendingVideo(long ownerId) {
		return db.hasPendingVideo(ownerId);
	}

	public boolean rename(UUID id, long owner, String name) {
		return db.rename(name, id.toString(), owner) == 1;
	}

	public boolean restore(UUID id, long owner) {
		return db.restore(id.toString(), owner) == 1;
	}

	public boolean revise(UUID id, long owner, String prompt, String previous) {
		return db.revise(prompt, id.toString(), owner, previous) == 1;
	}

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
		return db.read(id.toString(), ownerId, lock)
				.map(rs -> {
					if (lock && rs.planningBusy())
						throw new CannotAcquireLockException("Planning already in progress");
					String stored = rs.ideas();
					String thread = rs.planningThread();
					return new Flow(rs.prompt(), stored == null ? null : json.readValue(stored, FlowIdeas.class).ideas(),
							thread == null ? null : json.readValue(thread, PlanningThread.class));
				});
	}

	public boolean hasStudio(UUID id) {
		return db.hasStudio(id.toString());
	}

	@Transactional
	public Flow claimPlanning(UUID id, long owner, UUID token) {
		var flow = lockForGeneration(id, owner).orElseThrow(DomainException::missing);
		if (hasStudio(id)) throw DomainException.conflict();
		db.claimPlanning(token.toString(), id.toString(), owner);
		return flow;
	}

	public void releasePlanning(UUID id, UUID token) {
		db.releasePlanning(id.toString(), token.toString());
	}

	public void saveThread(UUID id, long owner, String prompt, FlowIdeas ideas, PlanningThread thread, UUID token) {
		int changed = db.saveThread(
				prompt,
				ideas == null ? null : json.writeValueAsString(ideas),
				json.writeValueAsString(thread),
				id.toString(),
				owner,
				token.toString());
		if (changed != 1) throw DomainException.conflict();
	}

	public void saveIdeas(UUID id, long ownerId, FlowIdeas result) {
		db.saveIdeas(json.writeValueAsString(result), id.toString(), ownerId);
	}
}
