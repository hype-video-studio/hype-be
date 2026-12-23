package com.trendswhat.hypebe.generation.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Job;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Phase;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Consent;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Cut;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Snapshot;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Tier;
import com.trendswhat.hypebe.studio.service.LocalMovie;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalVideoServiceTest {
	@Test void waitingForTheEncoderDoesNotDownloadOrSubmitAgain(@TempDir Path root) throws Exception {
		var jobs = mock(ExternalVideoJobs.class);
		var files = mock(StudioFiles.class);
		var model = mock(GeminiOmniVideoModel.class);
		var slots = new StudioTranscodeSlots();
		var service = new ExternalVideoService(jobs, files, model, mock(LocalMovie.class), slots);
		var cut = new Cut(0, "Title", 5, 5, "Pan", false);
		var consent = new Consent(UUID.randomUUID(), "saved", Tier.OMNI_1080P, List.of(0), 522, true);
		var snapshot = new Snapshot(consent, "Topic", null, null, null, List.of(cut));
		var job = new Job(UUID.randomUUID(), UUID.randomUUID(), snapshot, Phase.WAITING, 2, 0, "mock-ticket", null);
		when(files.video(job.id())).thenReturn(root.resolve("saved.mp4"));
		when(jobs.move(any(), eq(1L), any(), eq(0), eq("mock-ticket"), isNull())).thenAnswer(call -> {
			Job old = call.getArgument(0);
			return new Job(old.id(), old.source(), old.snapshot(), call.getArgument(2), old.version() + 1, 0, old.ticket(), null);
		});
		doAnswer(call -> Files.writeString(call.<Path>getArgument(2), "clip")).when(model).retrieve(eq("mock-ticket"), any(), any());
		assertNotNull(slots.tryAcquire());
		var first = service.advance(job, 1, "test-mock-token");
		assertEquals(Phase.WAITING, first.phase());
		var next = new Job(job.id(), job.source(), snapshot, first.phase(), first.version(), 0, first.ticket(), null);
		assertEquals(Phase.WAITING, service.advance(next, 1, "test-mock-token").phase());
		verify(model).retrieve(eq("mock-ticket"), any(), any());
		verifyNoMoreInteractions(model);
		try (var children = Files.list(root)) {
			var entries = children.toList();
			assertEquals(1, entries.size());
			assertFalse(StudioFiles.projectAsset(entries.getFirst().getFileName().toString()));
			assertEquals("clip", Files.readString(entries.getFirst()));
		}
	}

	private Job createJob(Tier model, Phase phase) {
		var chosen = new Cut(0, "Title", 5, 5, "A steady pan", false);
		var consent = new Consent(UUID.randomUUID(), "review", model, List.of(0), model.usdMillis(5), true);
		var snapshot = new Snapshot(consent, "Topic", null, null, null, List.of(chosen));
		return new Job(UUID.randomUUID(), UUID.randomUUID(), snapshot, phase, 1, 0, null, null);
	}

	private ExternalVideoJobs movingJobs() {
		var jobs = mock(ExternalVideoJobs.class);
		when(jobs.move(any(), eq(1L), any(), anyInt(), any(), any())).thenAnswer(call -> {
			Job old = call.getArgument(0);
			return new Job(old.id(), old.source(), old.snapshot(), call.getArgument(2), old.version() + 1,
					call.getArgument(3), call.getArgument(4), call.getArgument(5));
		});
		return jobs;
	}

	@Test void oldJobsCanBeClosedLocallyButNeverSubmittedPolledOrComposed(@TempDir Path root) throws Exception {
		var jobs = movingJobs();
		var files = mock(StudioFiles.class);
		var model = mock(GeminiOmniVideoModel.class);
		var movie = mock(LocalMovie.class);
		var service = new ExternalVideoService(jobs, files, model, movie, new StudioTranscodeSlots());
		for (var phase : List.of(Phase.READY, Phase.WAITING, Phase.SUBMITTING, Phase.POLLING, Phase.ASSEMBLE, Phase.COMPOSING)) {
			var old = createJob(Tier.PRO, phase);
			when(files.video(old.id())).thenReturn(Files.createDirectory(root.resolve(old.id().toString())).resolve("out.mp4"));
			assertThrows(DomainException.class, () -> service.advance(old, 1, "test-mock-token"));
			assertThrows(DomainException.class, () -> service.keepFinished(old, 1));
			assertEquals(Phase.CLOSED, service.close(old, 1).phase());
		}
		verifyNoInteractions(model, movie);
	}

	@Test void ambiguousSubmissionsCannotBeResentAndQuotaOrAuthErrorsStopTheBatch() {
		var jobs = movingJobs();
		var model = mock(GeminiOmniVideoModel.class);
		var service = spy(new ExternalVideoService(jobs, mock(StudioFiles.class), model,
				mock(LocalMovie.class), new StudioTranscodeSlots()));
		doReturn(new byte[]{1, 2, 3}).when(service).reference(any(), eq(0));
		when(model.call(any())).thenThrow(new GeminiOmniVideoModel.Uncertain())
				.thenThrow(new GeminiOmniVideoModel.Quota()).thenThrow(new GeminiOmniVideoModel.Unauthorized());
		var job = createJob(Tier.OMNI_1080P, Phase.READY);
		var unknown = service.advance(job, 1, "test-mock-token");
		assertEquals(Phase.UNKNOWN, unknown.phase());
		assertEquals("CONFIRM_RECEIPT", unknown.error());
		var interrupted = new Job(job.id(), job.source(), job.snapshot(), unknown.phase(), unknown.version(), 0, null, unknown.error());
		assertThrows(DomainException.class, () -> service.advance(interrupted, 1, "test-mock-token"));
		var quota = service.advance(createJob(Tier.OMNI_1080P, Phase.READY), 1, "test-mock-token");
		assertEquals(Phase.READY, quota.phase());
		assertEquals("QUOTA", quota.error());
		var denied = service.advance(createJob(Tier.OMNI_720P, Phase.READY), 1, "test-mock-token");
		assertEquals(Phase.READY, denied.phase());
		assertEquals("CHECK_KEY", denied.error());
		verify(model, times(3)).call(any());
		verifyNoMoreInteractions(model);
	}
}
