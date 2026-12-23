package com.trendswhat.hypebe.project.repository;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectCopyRepository {
	private final ProjectCopyMapper db;

	ProjectCopyRepository(ProjectCopyMapper db) {
		this.db = db;
	}

	public void copy(UUID sourceId, long owner, UUID id, String name) {
		String original = sourceId.toString();
		if (db.lockSource(original, owner).isEmpty()) {
			throw DomainException.missing();
		}
		String status = db.lockStatus(original).orElse("");
		if (status.endsWith("_PENDING") || status.equals("VIDEO_UNCERTAIN")) {
			throw DomainException.conflict();
		}
		db.copy(id.toString(), name, original);
		for (var child : ProjectTable.values()) {
			if (child.columns == null) continue;
			db.copyChildren(child, id.toString(), original);
		}
	}
}
