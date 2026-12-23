package com.trendswhat.hypebe.studio.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.generation.domain.WanDevice;
import com.trendswhat.hypebe.generation.domain.WanVideo;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.repository.RenditionRepository;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalRenditionsTest {
	private final StudioFiles files = mock(StudioFiles.class);
	private final StudioRepository projects = mock(StudioRepository.class);
	private final LocalRenditions renditions = new LocalRenditions(null, files, projects, null, mock(LocalMusic.class), mock(VideoQuota.class));
	private final UUID flow = UUID.randomUUID();
	private final UUID target = UUID.randomUUID();
	private final Studio.Selection choice = new Studio.Selection("idea-1", "제주", "산책", Studio.AudioMode.SILENT);
	private final Studio.Photo photo = new Studio.Photo("urn:hype:photo", null, "photo", "private");
	private final Studio.Script story = new Studio.Script("제주", null, List.of(
			new Studio.Cut("A", "A", "s", "m", null, photo, 0, 15, false),
			new Studio.Cut("B", "B", "s", "m", null, photo, 15, 30, false)));

	private Studio.Job complete(UUID active, UUID published) {
		return new Studio.Job(flow, "제주", Studio.Status.COMPLETE, choice, story,
				List.of(new Studio.Asset("model", Studio.AssetStatus.READY, "asset", null, null, null, 0, 0)),
				null, null, null, "script", null, "local", "{}",
				active, published, List.of());
	}

	@Test void aNewDefaultInvalidatesTheApprovalEvenIfTheScriptIsUnchanged() {
		var current = complete(null, UUID.randomUUID());
		var previous = complete(null, UUID.randomUUID());
		assertTrue(current.canGenerateShots());
		assertTrue(complete(null, null).canGenerateShots());
		assertTrue(complete(UUID.randomUUID(), previous.publishedRenderId()).canGenerateShots());
		assertEquals(current.scriptRevision(), previous.scriptRevision());
		assertNotEquals(current.generationRevision(), previous.generationRevision());
		assertEquals(current.generationRevision(), StudioDtos.View.from(current, null, null, null, true, true, null).generationRevision());
		var request = new WanVideo.Selection(UUID.randomUUID(), previous.generationRevision(),
				WanDevice.Profile.COMPACT, List.of(0), "waves", false, null, null, null);
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> request.verify(current)).reason());
	}

	@Test void chooseThePublishedFileIncludingOlderUnversionedMovies(@TempDir Path work) throws Exception {
		var timeline = work.resolve("timeline");
		when(files.renditionTimeline(target)).thenReturn(timeline);
		for (boolean legacy : List.of(true, false)) {
			var version = UUID.randomUUID();
			var job = complete(null, version);
			when(projects.findVersion(flow, version)).thenReturn(Optional.of(
					new Studio.Version(version, legacy, choice, story, List.of(), null, List.of())));
			renditions.stageFiles(job, target);
			verify(files).stageRendition(job, target, legacy ? null : version);
			assertEquals(legacy ? "legacy" : version.toString(), Files.readString(timeline));
		}
	}

	@Test void linksPreviewMasterAndMissingInputsWithoutChangingTheOriginal(@TempDir Path storage) throws Exception {
		var media = new StudioFiles();
		ReflectionTestUtils.setField(media, "root", storage);
		var initial = media.video(flow);
		var stage = media.video(target);
		Files.createDirectories(initial.getParent());
		Files.createDirectories(stage.getParent());
		Files.writeString(initial, "preview");
		Files.writeString(StudioFiles.localMaster(initial), "baseline master");
		// Identical preview bytes can correspond to different full-resolution renders.
		var ready = Files.writeString(stage.resolveSibling("ready.mp4"), "preview");
		Files.writeString(stage.resolveSibling(StudioFiles.localMaster(ready).getFileName()), "derived master");
		Files.writeString(media.photo(target, photo), "photo");
		String upload = UUID.randomUUID().toString();
		Files.writeString(media.audio(target, upload), "upload");

		var linked = new ArrayList<Path>();
		media.linkRendition(flow, target, ready, story, upload, linked);
		var version = media.video(flow, target);
		assertTrue(Files.isSameFile(ready, version));
		assertEquals("baseline master", Files.readString(StudioFiles.localMaster(initial)));
		assertEquals("derived master", Files.readString(StudioFiles.localMaster(version)));
		assertEquals("photo", Files.readString(media.photo(flow, photo)));
		assertEquals("upload", Files.readString(media.audio(flow, upload)));
		assertEquals(4, linked.size());

		MediaProcess.clear(stage.getParent());
		assertEquals("preview", Files.readString(version));
		assertEquals("preview", Files.readString(initial));
		assertEquals("derived master", Files.readString(StudioFiles.localMaster(version)));
	}

	@Test void retainsTheLegacyDefaultAndRollsBackOnlyNewFiles(@TempDir Path storage) throws Exception {
		var db = mock(JdbcClient.class);
		var sql = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
		@SuppressWarnings("unchecked")
		JdbcClient.MappedQuerySpec<String> locked = mock(JdbcClient.MappedQuerySpec.class);
		when(db.sql(anyString())).thenReturn(sql);
		when(sql.query(String.class)).thenReturn(locked);
		when(locked.optional()).thenReturn(Optional.of(flow.toString()));
		var media = new StudioFiles();
		ReflectionTestUtils.setField(media, "root", storage);
		var initial = media.video(flow);
		var stage = media.video(target);
		Files.createDirectories(initial.getParent());
		Files.createDirectories(stage.getParent());
		Files.writeString(initial, "initial");
		var ready = Files.writeString(stage.resolveSibling("ready.mp4"), "ready");
		Files.writeString(media.photo(target, photo), "photo");
		Files.writeString(media.renditionTimeline(target), "legacy");
		var timelines = mock(StudioTimelineRepository.class);
		var job = complete(null, null);
		when(projects.find(flow, 42L)).thenReturn(Optional.of(job));
		var service = new LocalRenditions(new RenditionRepository(db, JsonMapper.builder().build()), media, projects, timelines, mock(LocalMusic.class), mock(VideoQuota.class));

		TransactionSynchronizationManager.initSynchronization();
		try {
			service.publish(target, 42L, new LocalRenditions.Original(job), ready);
			verify(sql).param("legacy", true);
			verify(sql).param("legacy", false);
			verify(db, never()).sql(contains("SET status = 'COMPLETE'"));
			verify(timelines).snapshot(flow, "legacy", target);
			assertEquals("initial", Files.readString(initial));
			assertEquals("ready", Files.readString(media.video(flow, target)));
			for (var synchronization : TransactionSynchronizationManager.getSynchronizations())
				synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
			assertFalse(Files.exists(media.video(flow, target)));
			assertTrue(Files.isRegularFile(ready));
			assertEquals("initial", Files.readString(initial));
		} finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test void aSlowFirstRenderCannotOverwriteANewerDraft(@TempDir Path root) {
		var db = mock(JdbcClient.class);
		var query = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
		@SuppressWarnings("unchecked")
		JdbcClient.MappedQuerySpec<String> lock = mock(JdbcClient.MappedQuerySpec.class);
		when(db.sql(anyString())).thenReturn(query);
		when(query.query(String.class)).thenReturn(lock);
		when(lock.optional()).thenReturn(Optional.of(flow.toString()));
		var changed = new Studio.Script("다른 탭에서 수정한 제목", null, story.cuts());
		var current = new Studio.Job(flow, "제주", Studio.Status.REVIEW, choice, changed, List.of(),
				null, null, null, "changed", null, "local", "{}");
		when(projects.find(flow, 42L)).thenReturn(Optional.of(current));
		var service = new LocalRenditions(new RenditionRepository(db, JsonMapper.builder().build()), files, projects, null, mock(LocalMusic.class), mock(VideoQuota.class));
		var original = new LocalRenditions.Original(flow, choice, story, null);
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> service.publish(target, 42L, original, root.resolve("ready.mp4"))).reason());
		verifyNoInteractions(files);
		verify(query, never()).update();
	}

	@Test void useThePublishedSnapshotEvenIfTheLastAttemptUsedDifferentInputs() {
		var version = UUID.randomUUID();
		var job = complete(null, version);
		assertThrows(DomainException.class, () -> renditions.source(job));
		when(projects.findVersion(flow, version)).thenReturn(Optional.of(
				new Studio.Version(version, false, choice, story, List.of(), "changed", List.of())));
		var source = renditions.source(job);
		assertEquals("changed", source.audioUpload());
		assertEquals(List.of(), source.assets());
		assertEquals(job.generationRevision(), source.generationRevision());
		verifyNoInteractions(files);
	}
}
