package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalRenditionsTest {
	private final StudioFiles files = mock(StudioFiles.class);
	private final StudioRepository projects = mock(StudioRepository.class);
	private final LocalRenditions renditions = new LocalRenditions(null, null, files, projects);
	private final UUID flow = UUID.randomUUID();
	private final UUID target = UUID.randomUUID();
	private final Studio.Selection choice = new Studio.Selection(Studio.IdeaKind.kind1, "제주", "산책", Studio.AudioMode.SILENT);
	private final Studio.Photo photo = new Studio.Photo("urn:hype:photo", null, "photo", "private");
	private final Studio.Script story = new Studio.Script("제주", null, List.of(
			new Studio.Cut("A", "A", "s", "m", null, photo, 0, 15, false),
			new Studio.Cut("B", "B", "s", "m", null, photo, 15, 30, false)));

	private Studio.Job complete(UUID active, UUID published) {
		return new Studio.Job(flow, "제주", Studio.Status.COMPLETE, choice, story,
				List.of(mock(Studio.Asset.class)), null, null, null, "script", null, "local", "{}",
				active, published, List.of());
	}

	@Test void aNewDefaultInvalidatesTheApprovalEvenIfTheScriptIsUnchanged() {
		var current = complete(null, UUID.randomUUID());
		var previous = complete(null, UUID.randomUUID());
		assertTrue(current.canGenerateShots());
		assertTrue(complete(null, null).canGenerateShots());
		assertFalse(complete(UUID.randomUUID(), previous.publishedRenderId()).canGenerateShots());
		assertEquals(current.scriptRevision(), previous.scriptRevision());
		assertNotEquals(current.generationRevision(), previous.generationRevision());
		assertEquals(current.generationRevision(), current.view(null, null, null, true, true).generationRevision());
		var request = new WanVideoJobs.Selection(UUID.randomUUID(), previous.generationRevision(),
				WanVideoModel.Profile.COMPACT, List.of(0), "waves", false, null, null, null);
		assertThrows(ResponseStatusException.class, () -> request.verify(current));
	}

	@Test void chooseThePublishedFileIncludingOlderUnversionedMovies() throws Exception {
		for (boolean legacy : List.of(true, false)) {
			var version = UUID.randomUUID();
			var job = complete(null, version);
			when(projects.findVersion(flow, version)).thenReturn(Optional.of(
					new Studio.Version(version, legacy, choice, story, List.of(), null, List.of())));
			renditions.stageFiles(job, target);
			verify(files).stageRendition(job, target, legacy ? null : version);
		}
	}

	@Test void missingVersionsAndMismatchedInputsAreNeverSubstituted() {
		var version = UUID.randomUUID();
		var job = complete(null, version);
		assertThrows(ResponseStatusException.class, () -> renditions.stageFiles(job, target));
		when(projects.findVersion(flow, version)).thenReturn(Optional.of(
				new Studio.Version(version, false, choice, story, List.of(), "changed", List.of())));
		assertThrows(ResponseStatusException.class, () -> renditions.stageFiles(job, target));
		verifyNoInteractions(files);
	}
}
