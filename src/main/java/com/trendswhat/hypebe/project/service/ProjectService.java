package com.trendswhat.hypebe.project.service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.service.LocalExportHistory;
import com.trendswhat.hypebe.project.domain.TrashSnapshot;
import com.trendswhat.hypebe.project.dto.ProjectCopyDtos.Name;
import com.trendswhat.hypebe.project.dto.ProjectTrashDtos.Result;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ProjectService {
	private static final Logger log = LoggerFactory.getLogger(ProjectService.class);
	private final ProjectCopies copies;
	private final Optional<LocalProjects> local;
	private final Optional<LocalExportHistory> history;
	private final ProjectTrash trash;
	private final StudioFiles files;

	public ProjectService(ProjectCopies copies, Optional<LocalProjects> local, Optional<LocalExportHistory> history,
			ProjectTrash trash, StudioFiles files) {
		this.copies = copies;
		this.local = local;
		this.history = history;
		this.trash = trash;
		this.files = files;
	}

	public UUID copy(UUID source, long owner, Name request) {
		var name = request.name().strip();
		if (request.storyboardRevision() != null) {
			if (request.exportRevision() != null) throw DomainException.invalid();
			return local.orElseThrow(DomainException::missing)
					.copyStoryboard(source, owner, name, request.storyboardRevision());
		}
		if (request.exportRevision() != null) {
			return history.orElseThrow(DomainException::missing)
					.restore(source, owner, request.exportRevision(), name);
		}
		return copies.create(source, owner, name);
	}

	public Result moveToTrash(long owner, List<UUID> ids) {
		trash.move(owner, ids);
		return new Result(ids.size(), 0);
	}

	public TrashSnapshot previewTrash(long owner) {
		return trash.preview(owner);
	}

	public Result emptyTrash(long owner, String revision) {
		// ProjectTrash owns the transaction. Only remove files after its commit succeeds.
		var removed = trash.empty(owner, revision);
		int failures = 0;
		for (var id : removed) {
			try {
				files.purgeProject(id);
			} catch (IOException | SecurityException failure) {
				failures++;
				log.warn("Could not remove media for deleted project {}", id);
			}
		}
		return new Result(removed.size(), failures);
	}
}
