package com.trendswhat.hypebe.project.service;

import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.service.LocalExportHistory;
import com.trendswhat.hypebe.project.dto.ProjectCopyDtos.Name;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectServiceTest {
	private final ProjectCopies copies = mock(ProjectCopies.class);
	private final LocalProjects local = mock(LocalProjects.class);
	private final LocalExportHistory history = mock(LocalExportHistory.class);
	private final ProjectService projects = new ProjectService(copies, Optional.of(local), Optional.of(history),
			mock(ProjectTrash.class), mock(StudioFiles.class));
	private final UUID source = UUID.randomUUID();
	private final String revision = "a".repeat(64);

	@Test void selectsOnlyTheRequestedVersionAndPreservesOwnership() {
		var draft = UUID.randomUUID();
		var storyboard = UUID.randomUUID();
		var export = UUID.randomUUID();
		when(copies.create(source, 8, "일반")).thenReturn(draft);
		when(local.copyStoryboard(source, 8, "대본", revision)).thenReturn(storyboard);
		when(history.restore(source, 8, revision, "완료본")).thenReturn(export);

		assertEquals(draft, projects.copy(source, 8, new Name(" 일반 ", null, null)));
		assertEquals(storyboard, projects.copy(source, 8, new Name(" 대본 ", null, revision)));
		assertEquals(export, projects.copy(source, 8, new Name(" 완료본 ", revision, null)));
	}

	@Test void rejectsAmbiguousOrUnavailableVersionsBeforeCreatingAnything() {
		var remote = new ProjectService(copies, Optional.empty(), Optional.empty(), mock(ProjectTrash.class), mock(StudioFiles.class));
		assertEquals(DomainException.Reason.INVALID_INPUT, assertThrows(DomainException.class,
				() -> projects.copy(source, 8, new Name("작업", revision, revision))).reason());
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> remote.copy(source, 8, new Name("작업", null, revision))).reason());
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> remote.copy(source, 8, new Name("작업", revision, null))).reason());
		verifyNoInteractions(copies, local, history);
	}
}
