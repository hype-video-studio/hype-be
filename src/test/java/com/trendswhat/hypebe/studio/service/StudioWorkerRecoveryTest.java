package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.ResourceAccessException;

import static com.trendswhat.hypebe.studio.domain.Studio.AssetStatus.*;
import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class StudioWorkerRecoveryTest {
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final StudioFiles files = mock(StudioFiles.class);
	private final MediaGenerator previousProvider = mock(MediaGenerator.class);
	private final MediaGenerator defaultProvider = mock(MediaGenerator.class);
	private final Studio.Segment segment = new Studio.Segment(0, 10, 10, List.of(new Studio.Shot(0, 0, 10)));

	@Test
	void savesTheCompletedAssetFromTheProviderThatOriginallyAcceptedIt() throws Exception {
		var asset = submitted();
		var job = job(asset);
		var worker = worker(job);
		when(previousProvider.canRead()).thenReturn(true);
		when(previousProvider.result("existing-job")).thenReturn("asset-locator");
		when(files.storeAsset(job.id(), asset, "asset-locator", previousProvider)).thenReturn("sha256");

		worker.process();

		verify(jobs).checkpoint(job, List.of(asset.stored("sha256")));
		verify(jobs).finish(job, VIDEO_PENDING, job.script(), null, 0);
		verify(previousProvider, never()).submitSegment(any(), any(), any());
		verify(defaultProvider, never()).result(any());
	}

	@Test
	@SuppressWarnings({"rawtypes", "unchecked"})
	void keepsTheExistingTicketWhenDownloadingFails() throws Exception {
		var asset = submitted();
		var job = job(asset);
		var worker = worker(job);
		when(previousProvider.canRead()).thenReturn(true);
		when(previousProvider.result("existing-job")).thenReturn("expired");
		when(files.storeAsset(job.id(), asset, "expired", previousProvider)).thenThrow(new IOException());

		worker.process();

		ArgumentCaptor<List<Studio.Asset>> saved = ArgumentCaptor.forClass((Class) List.class);
		verify(jobs).checkpoint(eq(job), saved.capture());
		var kept = saved.getValue().getFirst();
		assertEquals(SUBMITTED, kept.status());
		assertEquals("existing-job", kept.remoteId());
		assertEquals(1, kept.retryCount());
		verify(jobs).finish(job, VIDEO_PENDING, job.script(), "RESULT_RETRY", 12);
		verify(previousProvider, never()).submitSegment(any(), any(), any());
	}

	@Test
	void doesNotAutomaticallySubmitAfterAnAmbiguousResponse() {
		var waiting = Studio.Asset.waiting("previous", segment);
		var job = job(waiting);
		var worker = worker(job);
		when(previousProvider.available()).thenReturn(true);
		when(previousProvider.submitSegment(eq(job.id()), eq(segment), any()))
				.thenThrow(new ResourceAccessException("No response"));

		worker.process();

		var uncertain = waiting.withStatus(SUBMITTING, null, null);
		verify(jobs).checkpoint(job, List.of(uncertain));
		verify(jobs).finish(job, VIDEO_UNCERTAIN, job.script(), "SUBMISSION_UNCERTAIN", 0);

		var resumed = job(uncertain);
		when(jobs.claim()).thenReturn(Optional.of(resumed));
		worker.process();
		verify(jobs).finish(resumed, VIDEO_UNCERTAIN, resumed.script(), "SUBMISSION_UNCERTAIN", 0);
		verify(previousProvider, times(1)).submitSegment(any(), any(), any());
	}

	private StudioWorker worker(Studio.Job job) {
		when(previousProvider.id()).thenReturn("previous");
		when(defaultProvider.id()).thenReturn("current");
		var providers = new StudioProviders(List.of(), List.of(defaultProvider, previousProvider), List.of(),
				"openai", "current", "ace-step");
		when(jobs.claim()).thenReturn(Optional.of(job));
		when(jobs.checkpoint(eq(job), any())).thenReturn(true);
		return new StudioWorker(jobs, mock(StudioReferences.class), providers, files,
				mock(com.trendswhat.hypebe.flow.service.TravelDestinations.class));
	}

	private Studio.Asset submitted() {
		return Studio.Asset.waiting("previous", segment).withStatus(SUBMITTED, "existing-job", null);
	}

	private static Studio.Job job(Studio.Asset asset) {
		var script = new Studio.Script("검증", null, List.of());
		return new Studio.Job(UUID.randomUUID(), "검증", VIDEO_PENDING,
				new Studio.Selection("story", "검증", "검증", Studio.AudioMode.SILENT),
				script, List.of(asset), null, "lease", null, null, null, "openai", null);
	}
}
