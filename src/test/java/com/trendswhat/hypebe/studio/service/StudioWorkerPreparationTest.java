package com.trendswhat.hypebe.studio.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StudioWorkerPreparationTest {
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final StudioReferences references = mock(StudioReferences.class);
	private final ScriptGenerator writer = mock(ScriptGenerator.class);
	private final StudioProviders providers = mock(StudioProviders.class);
	private final StudioWorker worker = new StudioWorker(jobs, references, providers, mock(StudioFiles.class),
			mock(com.trendswhat.hypebe.flow.service.TravelDestinations.class));

	@Test
	void makesTheDraftAvailableBeforeLookingForPhotos() {
		var job = pending(null);
		var cut = new Studio.DraftCut("근정전", "경복궁 근정전", "정면 전경", "천천히 전진", null, 10, false);
		when(jobs.claim()).thenReturn(Optional.of(job));
		when(writer.available()).thenReturn(true);
		when(providers.script(job.scriptProvider())).thenReturn(writer);
		when(jobs.beginScriptSubmission(job)).thenReturn(true);
		when(writer.generate(eq(job.prompt()), eq(job.selection()), any()))
				.thenReturn(new Studio.Draft("서울 여행", null, List.of(cut, cut, cut)));
		when(jobs.checkpointScript(eq(job), any())).thenReturn(true);
		when(references.resolve(eq(job.id()), any(), any())).thenAnswer(call -> {
			Studio.Script draft = call.getArgument(1);
			Predicate<Studio.Script> saveProgress = call.getArgument(2);
			var photo = new Studio.Photo("https://example.com/image.jpg", "https://example.com", "사진 출처",
					"CC BY 4.0", null, null, "fingerprint");
			var first = draft.cuts().getFirst().withPhoto(photo);
			var progressed = new Studio.Script(draft.title(), draft.musicStyle(),
					List.of(first, draft.cuts().get(1), draft.cuts().get(2)));
			assertTrue(saveProgress.test(progressed));
			return Optional.of(progressed);
		});

		worker.process();

		var steps = inOrder(jobs, references);
		var draft = ArgumentCaptor.forClass(Studio.Script.class);
		steps.verify(jobs).checkpointScript(eq(job), draft.capture());
		steps.verify(references).resolve(eq(job.id()), eq(draft.getValue()), any());
		var progress = ArgumentCaptor.forClass(Studio.Script.class);
		steps.verify(jobs).checkpointScript(eq(job), progress.capture());
		steps.verify(jobs).finish(job, Studio.Status.REVIEW, progress.getValue(), null, 0);
		assertEquals(30, draft.getValue().cuts().getLast().endSecond());
		assertTrue(draft.getValue().cuts().stream().allMatch(scene -> scene.photo() == null));
		assertEquals(1, progress.getValue().cuts().stream().filter(scene -> scene.photo() != null).count());
	}

	@Test
	void requiresAnExplicitRetryAfterAnUnconfirmedPaidScriptRequest() {
		var initial = pending(null);
		var recovered = new Studio.Job(initial.id(), initial.prompt(), initial.status(), initial.selection(), null,
				List.of(), "SCRIPT_SUBMITTING", initial.leaseToken(), null, null, null, "openai", null);
		when(jobs.claim()).thenReturn(Optional.of(recovered));

		worker.process();

		verifyNoInteractions(writer);
		verify(jobs).finish(recovered, Studio.Status.SCRIPT_FAILED, null, "SCRIPT_RESPONSE_UNCERTAIN", 0);
	}

	@Test
	void resumesPhotoLookupUsingTheSavedDraft() {
		var draft = new Studio.Script("서울 여행", null, List.of());
		var job = pending(draft);
		when(jobs.claim()).thenReturn(Optional.of(job));
		when(references.resolve(eq(job.id()), eq(draft), any())).thenReturn(Optional.of(draft));

		worker.process();

		verifyNoInteractions(writer);
		verify(jobs).finish(job, Studio.Status.REVIEW, draft, null, 0);
	}

	@Test
	void doesNotFinalizeAfterLosingThePreparationLease() {
		var draft = new Studio.Script("서울 여행", null, List.of());
		var job = pending(draft);
		when(jobs.claim()).thenReturn(Optional.of(job));
		when(references.resolve(eq(job.id()), eq(draft), any())).thenAnswer(call -> {
			Predicate<Studio.Script> saveProgress = call.getArgument(2);
			assertTrue(!saveProgress.test(draft));
			return Optional.empty();
		});

		worker.process();

		verify(jobs, never()).finish(eq(job), any(), any(), any(), eq(0));
	}

	private static Studio.Job pending(Studio.Script draft) {
		var selection = new Studio.Selection("story", "서울 여행", "서울의 주요 풍경", Studio.AudioMode.SILENT);
		return new Studio.Job(UUID.randomUUID(), "서울 여행", Studio.Status.SCRIPT_PENDING, selection,
				draft, List.of(), null, "test-lease", null, null, null, "openai", null);
	}
}
