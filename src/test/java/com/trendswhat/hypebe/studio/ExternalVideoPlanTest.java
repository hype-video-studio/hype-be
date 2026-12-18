package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.ExternalVideoJobs.*;
import static com.trendswhat.hypebe.studio.ExternalVideoPlan.*;
import static org.junit.jupiter.api.Assertions.*;

class ExternalVideoPlanTest {
	private final StudioFiles files = new StudioFiles();
	private final Studio.Photo photo = new Studio.Photo("urn:hype:card:1", null, "Hype", "장소 카드");
	private Studio.Cut shot(int from, int end) {
		return new Studio.Cut("컷", "부산", "야경", "가까이", "노래 내용", photo, from, end, false);
	}
	private Studio.Job project(Path root) throws Exception {
		ReflectionTestUtils.setField(files, "root", root);
		var id = UUID.randomUUID();
		Files.createDirectory(root.resolve(id.toString()));
		Files.writeString(files.photo(id, 0, photo), "photo");
		var selection = new Studio.Selection(Studio.IdeaKind.kind1, "빛", "시작", Studio.AudioMode.INSTRUMENTAL);
		return new Studio.Job(id, "private topic", Studio.Status.REVIEW, selection,
				new Studio.Script("여행", null, List.of(shot(0, 2), shot(2, 15), shot(15, 30))),
				List.of(), null, null, null, "saved", null, "local", "{}");
	}

	@Test void bindsASelectionToTheActualImagesAndServerPrice(@TempDir Path root) throws Exception {
		var source = project(root);
		var quote = quote(source, files, null);
		assertNull(quote.unavailable());
		assertEquals(source.scriptRevision(), quote.scriptRevision());
		var approval = new Consent(UUID.randomUUID(), quote.revision(), Tier.STANDARD, List.of(0, 2), 18 * 84, true);
		var snapshot = approve(source, approval, quote);
		assertEquals(List.of(3, 15), snapshot.chosen().stream().map(Cut::billableSeconds).toList());
		assertFalse(snapshot.chosen().getFirst().prompt().contains("노래 내용"));
		assertFalse(snapshot.chosen().getFirst().prompt().contains("private topic"));
		assertThrows(ResponseStatusException.class, () -> approve(source, approval, quote(source, files, UUID.randomUUID())));
		Files.writeString(files.photo(source.id(), 0, photo), "new photo");
		assertThrows(ResponseStatusException.class, () -> approve(source, approval, quote(source, files, null)));
	}

	@Test void rejectsStaleOrIncompleteApprovalsAndDuplicateActions(@TempDir Path root) throws Exception {
		var source = project(root);
		var menu = quote(source, files, null);
		var id = UUID.randomUUID();
		var revision = menu.revision();
		for (var invalid : List.of(
				new Consent(id, revision, Tier.STANDARD, List.of(0), 252, false),
				new Consent(id, revision, Tier.STANDARD, List.of(0, 0), 252, true),
				new Consent(id, revision, Tier.STANDARD, List.of(0, 5), 252, true),
				new Consent(id, revision, Tier.PRO, List.of(0), 252, true),
				new Consent(id, revision, Tier.PRO, List.of(), 0, true)))
			assertThrows(ResponseStatusException.class, () -> approve(source, invalid, menu));
		var consent = new Consent(id, revision, Tier.PRO, List.of(0), 336, true);
		var job = new Job(UUID.randomUUID(), source.id(), approve(source, consent, menu), Phase.READY, 3, 0, null, null);
		assertThrows(ResponseStatusException.class, () -> job.verify(2, revision, 336, true));
		assertThrows(ResponseStatusException.class, () -> job.verify(3, revision, 0, true));
		assertThrows(ResponseStatusException.class, () -> job.verify(3, revision, 336, false));
		job.verify(3, revision, 336, true);
	}

	@Test void lostSubmissionsCannotBeAutomaticallyRetried() {
		assertEquals(Phase.UNKNOWN, Phase.SUBMITTING.afterInterruption());
		assertTrue(Phase.UNKNOWN.active());
		assertEquals(Phase.WAITING, Phase.POLLING.afterInterruption());
		assertEquals(Phase.ASSEMBLE, Phase.COMPOSING.afterInterruption());
		assertFalse(Phase.COMPLETE.active());
	}
}
