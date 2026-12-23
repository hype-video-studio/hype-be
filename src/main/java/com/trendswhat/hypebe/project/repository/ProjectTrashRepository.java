package com.trendswhat.hypebe.project.repository;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.project.domain.TrashSnapshot;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ProjectTrashRepository {
	private final ProjectTrashMapper db;
	private final JsonMapper json;

	public ProjectTrashRepository(ProjectTrashMapper db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public boolean moveBatch(long owner, List<String> batch) {
		var eligible = db.eligible(owner, batch);
		// Stale, busy and foreign selections all roll back the entire operation.
		if (eligible.size() != batch.size()) return false;
		int moved = db.moveBatch(owner, eligible);
		db.clearPending(owner, eligible);
		return moved == eligible.size();
	}

	public TrashSnapshot read(long owner, boolean lock) {
		var rows = db.read(owner, lock).stream()
				.map(rs -> new TrashSnapshot.Entry(UUID.fromString(rs.id()), rs.title(),
						rs.deletedAt().toInstant(), rs.busy())).toList();
		return new TrashSnapshot(rows, Studio.digest(json.writeValueAsBytes(rows)));
	}

	public boolean deleteBatch(long owner, List<String> batch) {
		// Only the IDs just locked for this owner can enter a child-table delete.
		db.deleteExternal(batch);
		for (var table : List.of(ProjectTable.values()).reversed()) {
			db.deleteChildren(table, batch);
		}
		int removed = db.deleteBatch(owner, batch);
		return removed == batch.size();
	}
}
