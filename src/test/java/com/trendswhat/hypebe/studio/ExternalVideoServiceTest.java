package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.trendswhat.hypebe.studio.ExternalVideoJobs.*;
import static com.trendswhat.hypebe.studio.ExternalVideoPlan.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalVideoServiceTest {
	@Test void waitingForTheEncoderDoesNotDownloadOrSubmitAgain(@TempDir Path root) throws Exception {
		var jobs = mock(ExternalVideoJobs.class);
		var files = mock(StudioFiles.class);
		var model = mock(KlingVideoModel.class);
		var slots = new StudioTranscodeSlots();
		var service = new ExternalVideoService(jobs, files, model, mock(LocalMovie.class), slots);
		var cut = new Cut(0, "Title", 5, 5, "Pan", false);
		var consent = new Consent(UUID.randomUUID(), "saved", Tier.STANDARD, List.of(0), 420, true);
		var snapshot = new Snapshot(consent, "Topic", null, null, null, List.of(cut));
		var job = new Job(UUID.randomUUID(), UUID.randomUUID(), snapshot, Phase.WAITING, 2, 0, "mock-ticket", null);
		when(files.video(job.id())).thenReturn(root.resolve("saved.mp4"));
		when(jobs.move(any(), eq(1L), any(), eq(0), eq("mock-ticket"), isNull())).thenAnswer(call -> {
			Job old = call.getArgument(0);
			return new Job(old.id(), old.source(), old.snapshot(), call.getArgument(2), old.version() + 1, 0, old.ticket(), null);
		});
		doAnswer(call -> Files.writeString(call.<Path>getArgument(2), "clip")).when(model).retrieve(eq("mock-ticket"), any(), any());
		assertTrue(slots.tryAcquire());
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
}
