package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectTrashTest {
	private final JdbcClient db = mock(JdbcClient.class);
	private final ProjectTrash trash = new ProjectTrash(db, JsonMapper.builder().build());
	private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

	@Test void rejectsEmptyOrRepeatedTargetsBeforeQuerying() {
		for (var ids : List.of(List.<UUID>of(), List.of(first, first)))
			assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> trash.move(5, ids)).getStatusCode());
		verifyNoInteractions(db);
	}

	@Test void aPartialOwnerMatchCannotMoveAnyProject() {
		var selected = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
		when(db.sql(contains("SELECT f.id"))).thenReturn(selected);
		@SuppressWarnings("unchecked") JdbcClient.MappedQuerySpec<String> ids = mock(JdbcClient.MappedQuerySpec.class);
		when(selected.query(String.class)).thenReturn(ids);
		when(ids.list()).thenReturn(List.of(first.toString()));
		assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class, () -> trash.move(5, List.of(first, second))).getStatusCode());
		verify(selected).param("owner", 5L);
		verify(db, never()).sql(contains("UPDATE flow SET"));
	}

	@Test void staleOrBusySnapshotCannotBeEmptied() {
		var selected = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
		when(db.sql(contains("SELECT f.id"))).thenReturn(selected);
		@SuppressWarnings("unchecked") JdbcClient.MappedQuerySpec<ProjectTrash.Entry> result = mock(JdbcClient.MappedQuerySpec.class);
		when(selected.query(org.mockito.ArgumentMatchers.<RowMapper<ProjectTrash.Entry>>any())).thenReturn(result);
		var entry = new ProjectTrash.Entry(first, "경주", Instant.EPOCH, false);
		var again = new ProjectTrash.Entry(first, "경주", Instant.EPOCH.plusSeconds(1), false);
		var busy = new ProjectTrash.Entry(second, "강릉", Instant.EPOCH, true);
		when(result.list()).thenReturn(List.of(entry));
		var original = trash.preview(5);
		for (var changed : List.of(List.of(again), List.of(entry, again), List.<ProjectTrash.Entry>of(), List.of(busy))) {
			when(result.list()).thenReturn(changed);
			assertThrows(ResponseStatusException.class, () -> trash.empty(5, original.revision()));
		}
		var busyPreview = trash.preview(5);
		assertThrows(ResponseStatusException.class, () -> trash.empty(5, busyPreview.revision()));
		verify(db, never()).sql(contains("DELETE"));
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
		var owner = mock(Users.class);
		var user = mock(OidcUser.class);
		when(user.getSubject()).thenReturn("owner");
		when(owner.idForSubject("owner")).thenReturn(9L);
		var service = mock(ProjectTrash.class);
		var files = mock(StudioFiles.class);
		var controller = new ProjectTrashController(owner, service, files);
		var confirm = new ProjectTrashController.Approval(true, "c".repeat(64));
		when(service.empty(9, confirm.revision())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT))
				.thenReturn(List.of(first, second));
		assertThrows(ResponseStatusException.class, () -> controller.empty(confirm, user));
		verifyNoInteractions(files);
		doThrow(new java.io.IOException()).when(files).purgeProject(first);
		assertEquals(new ProjectTrashController.Result(2, 1), controller.empty(confirm, user));
		verify(files).purgeProject(second);
	}
}
