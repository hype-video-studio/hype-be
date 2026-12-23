package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.project.service.LocalProjects;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalScoreTest {
	private final UUID id = UUID.randomUUID();
	private final LocalMovie movie = mock(LocalMovie.class);
	private final LocalMusic music = mock(LocalMusic.class);
	private final StudioFiles files = new StudioFiles();
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final LocalRenditions renditions = new LocalRenditions(null, files, jobs, null, music, mock(VideoQuota.class));
	private final LocalStoryboards boards = new LocalStoryboards(null, movie, files, new StudioTranscodeSlots(),
			mock(LocalProjects.class), renditions, music);
	private final Studio.Selection choice = new Studio.Selection("idea-1", "부산", "바다의 노을", Studio.AudioMode.INSTRUMENTAL);
	private final Studio.Photo photo = new Studio.Photo("urn:hype:card:1", null, "Hype", "장소 카드");
	private final Studio.Script script = new Studio.Script("부산의 노을", "해 질 무렵", List.of(
			new Studio.Cut("첫 컷", "부산", "바다", "파도", null, photo, 0, 30, false)));
	private final byte[] audio = new byte[] {4, 5, 6};

	private Studio.Job job(Studio.Selection selection, String upload) {
		return new Studio.Job(id, choice.title(), Studio.Status.REVIEW, selection, script, List.of(),
				null, null, upload, "draft", null, Studio.LOCAL_OPENAI, "previous");
	}

	@Test void quoteOnlyIncludesARequestedScoreAndBindsTheAudioToTheReviewedRevision() {
		var queries = new StudioQueries(jobs, mock(StudioProviders.class), files, Optional.of(mock(LocalStoryboards.class)));
		var scored = queries.view(job(choice, null));
		var uploaded = queries.view(job(choice, "my-track"));
		var silent = queries.view(job(choice.withoutScore(), null));
		assertEquals("local-photo", scored.videoPlan().provider());
		assertEquals(30, scored.videoPlan().newWork().seconds());
		assertEquals("ace-step-local", scored.videoPlan().newAudio().provider());
		assertEquals(0, scored.videoPlan().estimatedTotalUsd().signum());
		assertNull(uploaded.videoPlan().newAudio());
		assertNull(silent.videoPlan().newAudio());
		assertNotEquals(silent.videoRevision(), scored.videoRevision());
		assertNotEquals(uploaded.videoRevision(), scored.videoRevision());
		assertNotEquals(silent.generationRevision(), scored.generationRevision());
		assertNotEquals(uploaded.generationRevision(), scored.generationRevision());
		verifyNoInteractions(music);
	}

	@Test void localMasterUsesTheExplicitPresetAndDiscardsItsTemporaryAudio(@TempDir Path root) throws Exception {
		ReflectionTestUtils.setField(files, "root", root);
		when(music.compose("해 질 무렵", false)).thenReturn(audio);
		var called = new java.util.concurrent.atomic.AtomicReference<Path>();
		doAnswer(call -> {
			Path path = call.getArgument(2);
			assertArrayEquals(audio, Files.readAllBytes(path));
			called.set(path);
			return null;
		}).when(movie).compose(eq(id), anyList(), any(Path.class), eq(EditorResolution.FHD), any());
		boards.render(job(choice, null), 7L);
		assertFalse(Files.exists(called.get()));
		var own = job(choice, UUID.randomUUID().toString());
		var mp3 = files.audio(id, own.audioUpload());
		Files.createDirectories(mp3.getParent());
		Files.write(mp3, audio);
		boards.render(own, 7L);
		assertArrayEquals(audio, Files.readAllBytes(mp3));
		boards.render(job(choice.withoutScore(), null), 7L);
		verify(movie).compose(eq(id), anyList(), eq(mp3), eq(EditorResolution.FHD), any());
		verify(movie).compose(eq(id), anyList(), isNull(), eq(EditorResolution.FHD), any());
		verify(music).compose("해 질 무렵", false);
	}

	@Test void effectsReuseAnExistingTrackOrOneStagedScoreAcrossAssemblyRetries(@TempDir Path root) throws Exception {
		ReflectionTestUtils.setField(files, "root", root);
		var target = UUID.randomUUID();
		Files.createDirectories(files.video(target).getParent());
		var original = new LocalRenditions.Original(job(choice, null));
		when(music.compose("해 질 무렵", false)).thenReturn(audio);
		var soundtrack = renditions.soundtrack(target, original);
		assertArrayEquals(audio, Files.readAllBytes(soundtrack));
		assertEquals(soundtrack, renditions.soundtrack(target, original));
		assertNull(renditions.soundtrack(target, new LocalRenditions.Original(job(choice.withoutScore(), null))));
		Files.writeString(files.originalFootage(target), "finished master");
		assertNull(renditions.soundtrack(target, original));
		verify(music).compose("해 질 무렵", false);
	}

	@Test void localAudioFailureDoesNotPublishASilentMovie(@TempDir Path root) throws Exception {
		ReflectionTestUtils.setField(files, "root", root);
		var job = job(choice, null);
		when(jobs.claimLocalVideo()).thenReturn(Optional.of(job));
		when(jobs.localVideoOwner(job)).thenReturn(Optional.of(7L));
		when(music.compose(anyString(), anyBoolean())).thenThrow(new IOException("unavailable"));
		new LocalVideoWorker(jobs, boards).work();
		verify(jobs).finish(job, Studio.Status.VIDEO_FAILED, null, "MUSIC_FAILED", 0);
		verifyNoInteractions(movie);
	}

	@Test void arbitraryDraftTextMapsToAnInstalledPresetOnlyForInstrumental() {
		var written = new Studio.Script(script.title(), "Warm cello and piano", script.cuts());
		assertEquals("해 질 무렵", MusicPresets.withPreset(written, choice).musicStyle());
		assertSame(written, MusicPresets.withPreset(written, choice.withoutScore()));
	}
}
