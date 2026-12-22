package com.trendswhat.hypebe.studio.service;

import java.util.Optional;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class LocalVideoWorkerTest {
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final LocalStoryboards studio = mock(LocalStoryboards.class);
	private final Studio.Job job = mock(Studio.Job.class);
	private final LocalVideoWorker worker = new LocalVideoWorker(jobs, studio);

	@Test void exportsOnlyTheClaimedLocalJobForItsOwner() {
		when(jobs.claimLocalVideo()).thenReturn(Optional.of(job));
		when(jobs.localVideoOwner(job)).thenReturn(Optional.of(42L));
		worker.work();
		verify(studio).render(job, 42L);
		verify(jobs, never()).claim();
		verify(jobs, never()).claimLocalPhotos();
	}

	@Test void doesNotRenderDeletedOrReassignedWork() {
		when(jobs.claimLocalVideo()).thenReturn(Optional.of(job));
		when(jobs.localVideoOwner(job)).thenReturn(Optional.empty());
		worker.work();
		verifyNoInteractions(studio);
	}

	@Test void waitsForTheEncoderAndStopsOnInvalidMedia() {
		when(jobs.claimLocalVideo()).thenReturn(Optional.of(job));
		when(jobs.localVideoOwner(job)).thenReturn(Optional.of(42L));
		doThrow(DomainException.limitReached())
				.doThrow(DomainException.processingFailed())
				.when(studio).render(job, 42L);
		worker.work();
		verify(jobs).finish(job, Studio.Status.VIDEO_PENDING, null, "LOCAL_COMPOSE", 3);
		worker.work();
		verify(jobs).finish(job, Studio.Status.VIDEO_FAILED, null, "LOCAL_COMPOSE_FAILED", 0);
	}
}
