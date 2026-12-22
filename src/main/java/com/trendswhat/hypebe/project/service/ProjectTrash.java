package com.trendswhat.hypebe.project.service;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.project.domain.TrashSnapshot;
import com.trendswhat.hypebe.project.repository.ProjectTrashRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectTrash {
	private final ProjectTrashRepository trash;

	public ProjectTrash(ProjectTrashRepository trash) {
		this.trash = trash;
	}

	@Transactional
	public void move(long owner, List<UUID> selected) {
		if (selected.isEmpty() || new HashSet<>(selected).size() != selected.size())
			throw DomainException.invalid();
		for (var batch : batches(selected)) {
			if (!trash.moveBatch(owner, batch)) throw DomainException.conflict();
		}
	}

	@Transactional(readOnly = true)
	public TrashSnapshot preview(long owner) {
		return trash.read(owner, false);
	}

	@Transactional
	public List<UUID> empty(long owner, String revision) {
		// The user confirms one exact snapshot, never a page or a search result.
		var current = trash.read(owner, true);
		if (!current.canEmpty(revision)) throw DomainException.conflict();
		var ids = current.items().stream().map(TrashSnapshot.Entry::id).toList();
		for (var batch : batches(ids)) {
			if (!trash.deleteBatch(owner, batch)) throw DomainException.conflict();
		}
		return ids;
	}

	private static List<List<String>> batches(List<UUID> ids) {
		return ids.stream().map(UUID::toString).sorted().gather(java.util.stream.Gatherers.windowFixed(256)).toList();
	}
}
