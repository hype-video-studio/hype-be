package com.trendswhat.hypebe.project.controller;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.project.dto.ProjectTrashDtos;
import com.trendswhat.hypebe.project.repository.ProjectTrashMapper;
import com.trendswhat.hypebe.project.repository.ProjectTrashRepository;
import com.trendswhat.hypebe.project.service.ProjectCopies;
import com.trendswhat.hypebe.project.service.ProjectService;
import com.trendswhat.hypebe.project.service.ProjectTrash;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectTrashTest {
	private final ProjectTrashMapper db = mock(ProjectTrashMapper.class);
	private final ProjectTrash trash = new ProjectTrash(new ProjectTrashRepository(db, JsonMapper.builder().build()));
	private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

	@Test void rejectsEmptyOrRepeatedTargetsBeforeQuerying() {
		for (var ids : List.of(List.<UUID>of(), List.of(first, first)))
			assertEquals(DomainException.Reason.INVALID_INPUT, assertThrows(DomainException.class, () -> trash.move(5, ids)).reason());
		verifyNoInteractions(db);
	}

	@Test void aPartialOwnerMatchCannotMoveAnyProject() {
		when(db.eligible(eq(5L), anyList())).thenReturn(List.of(first.toString()));
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class, () -> trash.move(5, List.of(first, second))).reason());
		verify(db).eligible(eq(5L), anyList());
		verify(db, never()).moveBatch(anyLong(), anyList());
	}

	@Test void staleOrBusySnapshotCannotBeEmptied() {
		var entry = new ProjectTrashMapper.ReadRow(first.toString(), "경주", java.sql.Timestamp.from(Instant.EPOCH), false);
		var again = new ProjectTrashMapper.ReadRow(first.toString(), "경주", java.sql.Timestamp.from(Instant.ofEpochSecond(1)), false);
		var busy = new ProjectTrashMapper.ReadRow(second.toString(), "강릉", java.sql.Timestamp.from(Instant.EPOCH), true);
		when(db.read(eq(5L), anyBoolean())).thenReturn(List.of(entry));
		var original = trash.preview(5);
		for (var changed : List.of(List.of(again), List.of(entry, again), List.<ProjectTrashMapper.ReadRow>of(), List.of(busy))) {
			when(db.read(eq(5L), anyBoolean())).thenReturn(changed);
			assertThrows(DomainException.class, () -> trash.empty(5, original.revision()));
		}
		var busyPreview = trash.preview(5);
		assertThrows(DomainException.class, () -> trash.empty(5, busyPreview.revision()));
		verify(db, never()).deleteExternal(anyList());
	}

	@Test void mediaRemovalIsScopedToCommittedIdsAndNeverFollowsLinks(@TempDir Path root) throws Exception {
		var files = new StudioFiles();
		ReflectionTestUtils.setField(files, "root", root);
		var folder = Files.createDirectory(root.resolve(first.toString()));
		var kept = Files.createDirectory(root.resolve(second.toString()));
		Files.writeString(kept.resolve("kept.txt"), "kept");
		Files.writeString(Files.createDirectory(folder.resolve("clips")).resolve("test.txt"), "fixture");
		Files.createSymbolicLink(folder.resolve("link"), kept);
		files.purgeProject(first);
		files.purgeProject(first);
		assertFalse(Files.exists(folder));
		assertEquals("kept", Files.readString(kept.resolve("kept.txt")));
	}

	@Test void aDatabaseFailureNeverTouchesFilesAndCleanupFailureIsReported() throws Exception {
		var owner = mock(UserRepository.class);
		var user = mock(Principal.class);
		when(user.getName()).thenReturn("owner");
		when(owner.idForSubject("owner")).thenReturn(9L);
		var service = mock(ProjectTrash.class);
		var files = mock(StudioFiles.class);
		var projects = new ProjectService(mock(ProjectCopies.class), Optional.empty(), Optional.empty(), service, files);
		var controller = new ProjectTrashController(new AuthService(owner), projects);
		var confirm = new ProjectTrashDtos.Approval(true, "c".repeat(64));
		when(service.empty(9, confirm.revision())).thenThrow(DomainException.conflict())
				.thenReturn(List.of(first, second));
		assertThrows(DomainException.class, () -> controller.empty(confirm, user));
		verifyNoInteractions(files);
		doThrow(new java.io.IOException()).when(files).purgeProject(first);
		assertEquals(new ProjectTrashDtos.Result(2, 1), controller.empty(confirm, user));
		verify(files).purgeProject(second);
	}
}
