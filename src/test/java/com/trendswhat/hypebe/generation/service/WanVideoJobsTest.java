package com.trendswhat.hypebe.generation.service;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.generation.domain.WanDevice.Machine;
import com.trendswhat.hypebe.generation.domain.WanDevice.Profile;
import com.trendswhat.hypebe.generation.domain.WanVideo;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Clip;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Failed;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Output;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Request;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Response;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.LocalMovie;
import com.trendswhat.hypebe.studio.service.LocalRenditions;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WanVideoJobsTest {
	private final UUID source = UUID.randomUUID();
	private final WanVideoModel model = mock(WanVideoModel.class);
	private final StudioFiles files = mock(StudioFiles.class);
	private final LocalRenditions copies = mock(LocalRenditions.class);
	private final WanVideoJobs jobs = new WanVideoJobs(model, files, mock(LocalMovie.class), copies, new StudioTranscodeSlots());
	private final WanVideo.Selection request = new WanVideo.Selection(UUID.randomUUID(), "rev", Profile.STAGED,
			List.of(0, 2), "light surf", true, null, true, null);

	private void prepare(Path root) throws Exception {
		var image = root.resolve("photo.jpg");
		ImageIO.write(new BufferedImage(18, 32, BufferedImage.TYPE_INT_RGB), "jpeg", image.toFile());
		var photo = new Studio.Photo("urn:hype:reference:UPLOAD:1", null, "photo", "private");
		var cut = new Studio.Cut("A", "a", "s", "m", null, photo, 0, 10, false);
		var job = mock(Studio.Job.class);
		when(job.generationRevision()).thenReturn("rev");
		when(job.script()).thenReturn(new Studio.Script("trip", null, List.of(cut, cut, cut)));
		when(job.selection()).thenReturn(new Studio.Selection("idea-1", "부산", "산책", Studio.AudioMode.SILENT));
		when(copies.eligible(source, 8L)).thenReturn(job);
		when(copies.stage(eq(source), eq(8L), any(), eq("rev"))).thenReturn(job);
		when(files.video(any())).thenReturn(Files.createDirectories(root.resolve("output")).resolve("preview.mp4"));
		when(files.photo(any(), any())).thenReturn(image);
		var profiles = List.of(Profile.STAGED);
		when(model.inspect()).thenReturn(new Machine("Test", 8192, 7000, 16384, 8000, 0, profiles, profiles, null,
				true, true, true, null, java.util.Map.of()));
		when(model.enhance(any(), any(), eq(10), any(byte[].class), isNull()))
				.thenReturn(new Output(new byte[1], true), new Output(new byte[1], false));
	}

	private WanVideo.Status done() throws Exception {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (jobs.latest(source, 8L).active() && System.nanoTime() < end) Thread.sleep(10);
		var status = jobs.latest(source, 8L);
		assertFalse(status.active());
		assertNotNull(status.elapsedMillis());
		return status;
	}

	@Test void completedShotsHaveImmutableTimingsAndTheTotalStopsAtCompletion(@TempDir Path root) throws Exception {
		prepare(root);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var clip = new Response(new Clip(new byte[1], null));
		when(model.call(any(Request.class))).thenReturn(clip).thenAnswer(call -> {
			entered.countDown();
			if (!release.await(5, TimeUnit.SECONDS)) throw new Failed();
			return clip;
		});
		var first = jobs.start(source, 8L, request);
		assertNull(first.elapsedMillis());
		assertNull(first.projectId());
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			assertTrue(first.shotTimes().isEmpty());
			var middle = jobs.latest(source, 8L);
			assertNull(middle.elapsedMillis());
			assertEquals(1, middle.finished());
			assertEquals(0, middle.shotTimes().getFirst().index());
			assertNull(jobs.latest(source, 7L));
		} finally { release.countDown(); }
		var result = done();
		assertEquals("COMPLETE", result.phase());
		assertEquals(source, result.projectId());
		assertEquals(first.id(), result.id());
		assertEquals(2, result.enhanced());
		assertTrue(result.stabilizationRequested());
		assertTrue(result.shotTimes().getFirst().stabilized());
		assertFalse(result.shotTimes().getLast().stabilized());
		assertEquals(List.of(0, 2), result.shotTimes().stream().map(WanVideo.ShotTime::index).toList());
		long sum = result.shotTimes().stream().mapToLong(shot -> shot.generationMillis() + shot.finishingMillis()).sum();
		assertTrue(result.elapsedMillis() >= sum);
		when(copies.eligible(source, 8L).generationRevision()).thenReturn("newly-published");
		assertEquals(result, jobs.start(source, 8L, request));
		assertThrows(UnsupportedOperationException.class, () -> result.shotTimes().clear());
	}

	@Test void unfinishedShotDoesNotContributeFakeTimings(@TempDir Path root) throws Exception {
		prepare(root);
		when(model.call(any(Request.class))).thenReturn(new Response(new Clip(new byte[1], null))).thenThrow(new Failed());
		jobs.start(source, 8L, request);
		var result = done();
		assertEquals("PARTIAL", result.phase());
		assertEquals(source, result.projectId());
		assertEquals(1, result.finished());
		assertEquals(1, result.shotTimes().size());
		assertTrue(result.shotTimes().getFirst().enhanced());
	}
}
