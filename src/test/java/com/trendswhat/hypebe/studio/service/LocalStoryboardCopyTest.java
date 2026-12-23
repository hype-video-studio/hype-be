package com.trendswhat.hypebe.studio.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;

class LocalStoryboardCopyTest {
	private Studio.Job job(String url, Boolean imported) {
		var selection = new Studio.Selection("idea-1", "빛", "시작", Studio.AudioMode.INSTRUMENTAL);
		var photo = new Studio.Photo(url, null, "Hype", "장소 카드");
		var cuts = IntStream.range(0, 3).mapToObj(i -> new Studio.Cut("제목", "장소", "장면", "동작", null, photo,
				i * 10, (i + 1) * 10, false)).toList();
		var script = new Studio.Script("여행", null, cuts, null, imported);
		return new Studio.Job(UUID.randomUUID(), "여행", Studio.Status.COMPLETE, selection, script, List.of(), null,
				null, UUID.randomUUID().toString(), "{}", null, "local", "{}");
	}

	@Test void onlyPhotoBasedLocalRendersCanReopenAsAnEditableStoryboard() {
		var original = job("urn:hype:card:1", null);
		assertFalse(original.scriptEditable());
		assertTrue(original.canGenerateShots());
		var review = new Studio.Job(original.id(), original.prompt(), Studio.Status.REVIEW, original.selection(),
				original.script(), List.of(), null, null, null, "{}", null, "local", "{}");
		assertTrue(review.scriptEditable());
		assertFalse(review.canCopyStoryboard());
		assertTrue(original.canCopyStoryboard());
		assertTrue(StudioDtos.View.from(original, null, "1", null, true, true, null).canCopyStoryboard());
		assertFalse(StudioDtos.View.from(original, null, "1", null, true, false, null).canCopyStoryboard());
		assertFalse(job("urn:hype:sample:gyeongju:3", null).canCopyStoryboard());
		assertFalse(job("urn:hype:reference:UPLOAD:test", false).canCopyStoryboard());
		assertFalse(job("urn:hype:reference:UPLOAD:test", true).canCopyStoryboard());
	}

	@Test void aPhotoStoryboardCopyTracksThePublishedVersionAndRejectsAStaleTab() {
		var job = job("urn:hype:card:1", null);
		var published = new Studio.Job(job.id(), job.prompt(), Studio.Status.COMPLETE, job.selection(),
				job.script(), List.of(), null, null, job.audioUpload(), job.savedScript(), null, "local-openai", "{}",
				null, UUID.randomUUID(), List.of());
		assertTrue(job.canCopyStoryboard(job.scriptRevision()));
		assertTrue(published.canCopyStoryboard(published.generationRevision()));
		assertFalse(published.canCopyStoryboard(job.scriptRevision()));
		assertFalse(published.canCopyStoryboard(null));
	}

	@Test void copiesOnlySelectedInputsAndRemovesTheCopyOnRollback(@TempDir Path root) throws Exception {
		var source = job("urn:hype:card:2", null);
		var files = new StudioFiles();
		ReflectionTestUtils.setField(files, "root", root);
		var copy = UUID.randomUUID();
		var photo = source.script().cuts().getFirst().photo();
		Files.createDirectory(root.resolve(source.id().toString()));
		Files.writeString(files.video(source.id()), "movie");
		Files.writeString(files.photo(source.id(), photo), "cover");
		Files.writeString(files.referenceFile(source.id(), "unused"), "unused");
		assertThrows(java.nio.file.NoSuchFileException.class, () -> files.copyStoryboard(source, copy));
		Files.writeString(files.audio(source.id(), source.audioUpload()), "mp3");
		TransactionSynchronizationManager.initSynchronization();
		try {
			files.copyStoryboard(source, copy);
			assertEquals("cover", Files.readString(files.photo(copy, photo)));
			assertEquals("mp3", Files.readString(files.audio(copy, source.audioUpload())));
			assertFalse(Files.exists(files.video(copy)));
			assertFalse(Files.exists(files.referenceFile(copy, "unused")));
			TransactionSynchronizationManager.getSynchronizations().forEach(s ->
					s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
			assertFalse(Files.exists(root.resolve(copy.toString())));
			assertTrue(Files.exists(files.video(source.id())));
		} finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}
}
