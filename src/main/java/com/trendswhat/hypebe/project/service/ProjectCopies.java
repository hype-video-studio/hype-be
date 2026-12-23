package com.trendswhat.hypebe.project.service;

import java.io.IOException;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.project.repository.ProjectCopyRepository;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectCopies {
	private final ProjectCopyRepository copies;
	private final StudioFiles files;

	ProjectCopies(ProjectCopyRepository copies, StudioFiles files) {
		this.copies = copies;
		this.files = files;
	}

	@Transactional
	public UUID create(UUID sourceId, long owner, String name) {
		UUID id = UUID.randomUUID();
		copies.copy(sourceId, owner, id, name);
		try {
			files.copyProject(sourceId,id);
		} catch (IOException error) {
			throw new DomainException(DomainException.Reason.INSUFFICIENT_RESOURCES);
		}
		return id;
	}
}
