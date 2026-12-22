package com.trendswhat.hypebe.generation.domain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Job;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Phase;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Consent;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Cut;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Option;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Tier;
import com.trendswhat.hypebe.generation.service.ExternalVideoService;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import static com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.*;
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
		Files.writeString(files.photo(id, photo), "photo");
		var selection = new Studio.Selection("idea-1", "빛", "시작", Studio.AudioMode.INSTRUMENTAL);
		return new Studio.Job(id, "private topic", Studio.Status.REVIEW, selection,
				new Studio.Script("여행", null, List.of(shot(0, 2), shot(2, 15), shot(15, 30))),
				List.of(), null, null, null, "saved", null, "local", "{}");
	}

	@Test void bindsASelectionToTheActualImagesAndServerPrice(@TempDir Path root) throws Exception {
		var source = project(root);
		var quote = quote(source, files::photoFingerprint, null);
		assertNull(quote.unavailable());
		assertEquals(source.scriptRevision(), quote.scriptRevision());
		var approval = new Consent(UUID.randomUUID(), quote.revision(), Tier.OMNI_720P, List.of(0, 2), 1252, true);
		var snapshot = approve(source, approval, quote);
		assertEquals(List.of(3, 15), snapshot.chosen().stream().map(Cut::billableSeconds).toList());
		assertFalse(snapshot.chosen().getFirst().prompt().contains("노래 내용"));
		assertFalse(snapshot.chosen().getFirst().prompt().contains("private topic"));
		assertThrows(DomainException.class, () -> approve(source, approval, quote(source, files::photoFingerprint, UUID.randomUUID())));
		Files.writeString(files.photo(source.id(), photo), "new photo");
		assertThrows(DomainException.class, () -> approve(source, approval, quote(source, files::photoFingerprint, null)));
	}

	@Test void rejectsStaleOrIncompleteApprovalsAndDuplicateActions(@TempDir Path root) throws Exception {
		var source = project(root);
		var menu = quote(source, files::photoFingerprint, null);
		var id = UUID.randomUUID();
		var revision = menu.revision();
		for (var invalid : List.of(
				new Consent(id, revision, Tier.OMNI_720P, List.of(0), 209, false),
				new Consent(id, revision, Tier.OMNI_720P, List.of(0, 0), 209, true),
				new Consent(id, revision, Tier.OMNI_720P, List.of(0, 5), 209, true),
				new Consent(id, revision, Tier.OMNI_1080P, List.of(0), 209, true),
				new Consent(id, revision, Tier.OMNI_1080P, List.of(), 0, true)))
			assertThrows(DomainException.class, () -> approve(source, invalid, menu));
		var consent = new Consent(id, revision, Tier.OMNI_1080P, List.of(0), 313, true);
		var job = new Job(UUID.randomUUID(), source.id(), approve(source, consent, menu), Phase.READY, 3, 0, null, null);
		assertThrows(DomainException.class, () -> job.verify(2, revision, 313, true));
		assertThrows(DomainException.class, () -> job.verify(3, revision, 0, true));
		assertThrows(DomainException.class, () -> job.verify(3, revision, 313, false));
		job.verify(3, revision, 313, true);
	}

	@Test void lostSubmissionsCannotBeAutomaticallyRetried() {
		assertEquals(Phase.UNKNOWN, Phase.SUBMITTING.afterInterruption());
		assertTrue(Phase.UNKNOWN.active());
		assertEquals(Phase.WAITING, Phase.POLLING.afterInterruption());
		assertEquals(Phase.ASSEMBLE, Phase.COMPOSING.afterInterruption());
		assertFalse(Phase.COMPLETE.active());
	}

	@Test void acceptsSingleImportsWithoutSendingLocalNamesAndHonoursTheDurationLimit(@TempDir Path root) throws Exception {
		var first = project(root);
		var cut = new Studio.Cut("private-name", "private-address", "private-name.mp4", "private-action", null, photo, 0, 30, false);
		var script = new Studio.Script("private-name", null, List.of(cut), null, true);
		var source = new Studio.Job(first.id(), "private topic", Studio.Status.COMPLETE, first.selection(), script,
				List.of(), null, null, null, "saved", null, "local", "{}");
		assertTrue(source.canGenerateShots());
		assertFalse(source.canCopyStoryboard());
		assertTrue(StudioDtos.View.from(source, null, null, null, true, true, null).canGenerateShots());
		assertFalse(StudioDtos.View.from(source, null, null, null, true, false, null).canGenerateShots());
		var menu = quote(source, files::photoFingerprint, null);
		assertNull(menu.unavailable());
		var chosen = menu.cuts().getFirst();
		assertFalse(chosen.prompt().contains("private"));
		assertEquals(30, chosen.seconds());
		assertEquals(15, chosen.billableSeconds());
		assertTrue(ExternalVideoService.timing(chosen).contains("*30/15"));
		assertDoesNotThrow(() -> approve(source, new Consent(UUID.randomUUID(), menu.revision(),
				Tier.OMNI_1080P, List.of(0), 1564, true), menu));
		assertThrows(DomainException.class, () -> approve(source, new Consent(UUID.randomUUID(), menu.revision(),
				Tier.OMNI_1080P, List.of(0), 3128, true), menu));
	}

	@Test void freezesOnlyTheApprovedInstructionsAndKeepsTimingFromTheServer(@TempDir Path root) throws Exception {
		var source = project(root);
		var menu = quote(source, files::photoFingerprint, null);
		var chosen = List.of(0, 2);
		var prompts = List.of("조용한 아침\nKeep the bridge still.", "Gentle waves.");
		var consent = new Consent(UUID.randomUUID(), menu.revision(), Tier.OMNI_720P, chosen, 1252, true, prompts);
		var snapshot = approve(source, consent, menu);
		assertEquals(prompts, snapshot.chosen().stream().map(Cut::prompt).toList());
		assertEquals(chosen, snapshot.chosen().stream().map(Cut::index).toList());
		assertEquals(List.of(3, 15), snapshot.chosen().stream().map(Cut::billableSeconds).toList());
		assertNotEquals(menu.cuts().getFirst().prompt(), snapshot.chosen().getFirst().prompt());
		for (var invalid : List.of(List.of("one"), List.of("a", " "), List.of("a", "x".repeat(1501)),
				List.of("a", "bad\rheader"), List.of("a", "b", "c"))) {
			var wrong = new Consent(UUID.randomUUID(), menu.revision(), Tier.OMNI_720P, chosen, 1252, true, invalid);
			assertThrows(DomainException.class, () -> approve(source, wrong, menu));
		}
	}

	@Test void offersOnlyGoogleAndCalculatesOneRoundedTotalForAllCuts(@TempDir Path root) throws Exception {
		var source = project(root);
		var menu = quote(source, files::photoFingerprint, null);
		assertEquals(List.of("OMNI_1080P", "OMNI_720P"), menu.models().stream().map(Option::id).toList());
		assertEquals(List.of(104256, 69504), menu.models().stream().map(Option::usdMicrosPerSecond).toList());
		assertEquals(3128, Tier.OMNI_1080P.usdMillis(30));
		assertEquals(2086, Tier.OMNI_720P.usdMillis(30));
		assertEquals(1043, Tier.OMNI_720P.usdMillis(15));
		assertEquals(835, Tier.OMNI_1080P.usdMillis(8));
		assertEquals(EditorResolution.FHD, Tier.OMNI_1080P.grid);
		assertEquals(EditorResolution.HD, Tier.OMNI_720P.grid);
		for (var old : List.of(Tier.STANDARD, Tier.PRO)) {
			var consent = new Consent(UUID.randomUUID(), menu.revision(), old, List.of(0), 0, true);
			assertThrows(DomainException.class, () -> approve(source, consent, menu));
		}
	}
}
