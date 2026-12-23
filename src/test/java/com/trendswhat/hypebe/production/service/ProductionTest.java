package com.trendswhat.hypebe.production.service;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.generation.repository.VideoQuota;

import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.domain.ProductionWork;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.production.dto.ProductionDtos.View;
import com.trendswhat.hypebe.production.repository.ProductionRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.LyriaMusic;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static com.trendswhat.hypebe.production.domain.Production.Phase.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionTest {
	private final JsonMapper json = JsonMapper.builder().build();
	private final Production p = new Production();

	ProductionTest() {
		p.idea = new FlowIdeas.Idea("id", null, "월정교", "달빛", null);
		p.plan = new Production.Proposal("두 컷", List.of(new Production.Scene("도입", "월정교", "시작", false),
				new Production.Scene("마무리", "월정교", "끝", false)));
		p.phase = REVIEW;
	}

	private Production.Command approve(boolean confirmed) {
		return new Production.Command(p.revision, "approve", "id", List.of("첫 장면", "마지막"), null, null, confirmed);
	}

	@Test void browserCommandsWithoutConfirmationDeserializeButCannotAuthorizeGeneration() {
		var start = json.readValue("""
				{"action":"start","ideaId":"id"}
				""", Production.Command.class);
		assertEquals("start", start.action());
		assertFalse(start.hasApproval());
		var body = """
				{"action":"%s","ideaId":"id","revision":"%s","prompts":["시작","끝"],"message":"역삼역"}
				""";
		for (var action : List.of("save", "revise")) {
			p.apply(json.readValue(body.formatted(action, p.revision), Production.Command.class));
			assertEquals(action.equals("save") ? REVIEW : PLAN, p.phase);
		}
		p.phase = REVIEW;
		var approve = json.readValue(body.formatted("approve", p.revision), Production.Command.class);
		assertThrows(IllegalStateException.class, () -> p.apply(approve));
		assertEquals(REVIEW, p.phase);
	}

	@Test void exhaustedQuotaAllowsDraftChangesButCannotQueueEitherCut() {
		var id = UUID.randomUUID();
		var flows = mock(FlowRepository.class);
		var repository = mock(ProductionRepository.class);
		var quota = mock(VideoQuota.class);
		var service = new ProductionService(repository, flows, quota, null, null);
		when(flows.lockForGeneration(id, 7L)).thenReturn(Optional.of(new Flow("경주", List.of(p.idea), null)));
		when(repository.find(id, 7L)).thenReturn(Optional.of(p));
		doThrow(DomainException.limitReached()).when(quota).reserve(7L, id, false);

		service.command(id, 7L, new Production.Command(p.revision, "save", "id", approve(true).prompts(), null, null, null));
		verifyNoInteractions(quota);
		var failure = assertThrows(DomainException.class, () -> service.command(id, 7L, approve(true)));
		assertEquals(DomainException.Reason.LIMIT_REACHED, failure.reason());
		verify(repository, times(1)).save(id, p, null);
	}

	@Test void approvalCannotBeBypassedOrReplayed() {
		assertThrows(IllegalStateException.class, () -> p.apply(approve(false)));
		assertEquals(REVIEW, p.phase);
		p.apply(approve(true));
		assertEquals(SUGGEST, p.phase);
		assertEquals(VIDEO, p.parallel.tasks[0].phase);
		assertEquals(VIDEO, p.parallel.tasks[1].phase);
		assertThrows(IllegalStateException.class, () -> p.apply(approve(true)));
		var saved = json.readValue(json.writeValueAsString(p), Production.class);
		assertEquals("첫 장면", saved.script().cuts().getFirst().scene());
		assertEquals(15, saved.script().cuts().getFirst().endSecond());
		assertEquals(15, saved.script().cuts().getLast().startSecond());
		assertEquals(30, saved.script().cuts().getLast().endSecond());
		assertTrue(saved.script().hasSourceSound());
	}

	private void restoreLegacyVideo() {
		p.apply(approve(true));
		p.parallel = null;
		p.phase = VIDEO;
		p.index = 0;
	}

	@Test void expiredLeaseNeverReplaysAPaidSubmissionAndDownloadsKeepTheTicket() throws Exception {
		var repository = mock(ProductionRepository.class);
		var model = mock(GeminiOmniVideoModel.class);
		var media = mock(ProductionMedia.class);
		var worker = new ProductionWorker(repository, null, media, null, model, null, "fixture-key-123");
		var work = new ProductionWork(UUID.randomUUID(), 1, p, "token", true);
		restoreLegacyVideo();
		worker.run(work);
		assertEquals("UNCERTAIN", p.error);
		verifyNoInteractions(model);
		p.error = null;
		p.phase = DOWNLOAD;
		p.ticket = "ticket";
		doThrow(new GeminiOmniVideoModel.NotReady()).doNothing().when(media).download(any(), any(), any(), any());
		worker.run(work);
		assertEquals(DOWNLOAD, p.phase);
		assertEquals("ticket", p.ticket);
		assertFalse(json.writeValueAsString(View.from(p)).contains("ticket"));
		worker.run(work);
		assertEquals(VIDEO, p.phase);
		assertTrue(View.from(p).cuts().getFirst().ready());
		assertFalse(View.from(p).cuts().getLast().ready());
		assertNull(p.ticket);
		verifyNoInteractions(model);
	}

	@Test void silentSkipsMusicAndVocalRequiresExplicitApproval() {
		p.phase = MUSIC;
		assertThrows(IllegalStateException.class, () -> p.apply(new Production.Command(p.revision,
				"finish", "id", null, "노래", Studio.AudioMode.VOCAL, false)));
		p.apply(new Production.Command(p.revision, "finish", "id", null, "", Studio.AudioMode.SILENT, true));
		assertEquals(MIX, p.phase);
		assertArrayEquals(new byte[]{1,2,3}, LyriaMusic.decode(json.readTree("""
				{"candidates":[{"content":{"parts":[{"text":"ok"},{"inlineData":{"mimeType":"audio/mpeg","data":"AQID"}}]}}]}
				""")));
	}

	@Test void savesInteractionBeforePollingAndDoesNotResubmitAfterNetworkLossOrRestart() {
		var model = mock(GeminiOmniVideoModel.class);
		var worker = new ProductionWorker(mock(ProductionRepository.class), null, null, null, model, null, "fixture-key-123");
		var id = UUID.randomUUID();
		restoreLegacyVideo();
		when(model.submit(any())).thenReturn("job-id");
		when(model.poll(eq("job-id"), any())).thenThrow(new org.springframework.web.client.ResourceAccessException("timeout"))
				.thenThrow(new GeminiOmniVideoModel.NotReady()).thenReturn("file-id");
		worker.run(new ProductionWork(id, 1, p, "lease", false));
		assertEquals(POLL_VIDEO, p.phase);
		assertFalse(json.writeValueAsString(View.from(p)).contains("job-id"));
		var restored = json.readValue(json.writeValueAsString(p), Production.class);
		var work = new ProductionWork(id, 1, restored, "new", true);
		worker.run(work);
		worker.run(work);
		assertEquals("job-id", restored.interactionId);
		assertNull(restored.error);
		worker.run(work);
		assertEquals(DOWNLOAD, restored.phase);
		assertEquals("file-id", restored.ticket);
		verify(model, times(1)).submit(any());
	}

	@Test void transientDownloadTimeoutsRetryOnlyTheExistingFileAndStopAfterThreeAttempts() throws Exception {
		var repository = mock(ProductionRepository.class);
		var model = mock(GeminiOmniVideoModel.class);
		var media = mock(ProductionMedia.class);
		var worker = new ProductionWorker(repository, null, media, null, model, null, "fixture-key-123");
		var work = new ProductionWork(UUID.randomUUID(), 1, p, "token", false);
		p.phase = DOWNLOAD;
		p.ticket = "existing";
		p.downloadPolls = 5;
		doThrow(new org.springframework.web.client.ResourceAccessException("timeout"))
				.when(media).download(any(), any(), any(), any());
		for (int i = 1; i <= 3; i++) {
			worker.run(work);
			assertEquals(DOWNLOAD, p.phase);
			assertEquals("existing", p.ticket);
			assertEquals(i < 3 ? null : "DOWNLOAD", p.error);
		}
		p.apply(new Production.Command(p.revision, "retry", "id", null, null, null, true));
		worker.run(work);
		assertNull(p.error);
		assertEquals(DOWNLOAD, p.phase);
		verifyNoInteractions(model);
	}

	@Test void retryOnlyEditsTheFailedCutAndMusicFailureCanFinishWithoutAnotherCharge() {
		restoreLegacyVideo();
		p.index = 1;
		p.error = "REJECTED";
		p.apply(new Production.Command(p.revision, "retry", "id", null, "다시 쓴 마지막 장면", null, true));
		assertEquals("첫 장면", p.plan.cuts().getFirst().prompt());
		assertEquals("다시 쓴 마지막 장면", p.plan.cuts().getLast().prompt());
		assertTrue(View.from(p).cuts().getFirst().ready());
		assertEquals(1, p.index);
		p.phase = SCORE;
		p.error = "ACCESS";
		p.apply(new Production.Command(p.revision, "finish", "id", null, null, Studio.AudioMode.SILENT, true));
		assertEquals(MIX, p.phase);
		assertNull(p.error);
		assertNull(p.score);
	}

	@Test void twoCutsWithOneSilentSourceProduceThirtySecondsAndAnIndependentMusicTrack() throws Exception {
		org.junit.jupiter.api.Assumptions.assumeTrue(java.util.Arrays.stream(System.getenv("PATH").split(":"))
				.anyMatch(dir -> Files.isExecutable(java.nio.file.Path.of(dir, "ffmpeg"))));
		var files = new StudioFiles();
		var media = new ProductionMedia(files, null, null);
		var id = UUID.randomUUID();
		var dir = Files.createDirectories(files.video(id).getParent());
		try {
			MediaProcess.run(dir, List.of("ffmpeg","-v","error","-f","lavfi","-i","color=blue:s=90x160:r=24",
					"-f","lavfi","-i","sine=frequency=500","-t","15",media.clip(id,0).toString()),30);
			MediaProcess.run(dir, List.of("ffmpeg","-v","error","-f","lavfi","-i","color=red:s=90x160:r=24",
					"-t","15",media.clip(id,1).toString()),30);
			MediaProcess.run(dir, List.of("ffmpeg","-v","error","-f","lavfi","-i","sine=frequency=750","-t","45","song.wav"),30);
			var score = media.soundtrack(id, Files.readAllBytes(dir.resolve("song.wav")));
			media.mix(id, score);
			assertTrue(Files.isRegularFile(files.editorAudio(id, score.id())));
			for (var output : List.of(files.video(id), media.preview(id))) {
				MediaProcess.run(dir, List.of("ffprobe","-v","error","-show_entries","stream=codec_type,duration",
						"-of","json",output.toString()),10);
				var streams = json.readTree(Files.readString(dir.resolve("process.out"))).path("streams");
				assertEquals("video", streams.get(0).get("codec_type").asString());
				assertEquals("audio", streams.get(1).get("codec_type").asString());
				for (var stream : streams) assertEquals(30, Double.parseDouble(stream.get("duration").asString()), 0.05);
			}
		} finally {
			files.purgeProject(id);
		}
	}

	private ProductionWork claim(int slot) {
		p.parallel.tasks[slot].lease = UUID.randomUUID().toString();
		var snapshot = json.readValue(json.writeValueAsString(p), Production.class);
		return snapshot.parallel.prepare(UUID.randomUUID(), 1, snapshot, slot, false);
	}

	@Test void outOfOrderResultsAndEarlyMusicChoiceJoinOnlyOnce() {
		p.apply(approve(true));
		var first = claim(0);
		var second = claim(1);
		var suggestion = claim(2);
		suggestion.state().music = new Production.Music("배경", "악기", "노래");
		suggestion.state().phase = MUSIC;
		p.parallel.merge(p, suggestion);
		assertEquals(MUSIC, p.phase);
		var command = new Production.Command(p.revision, "finish", "id", null, "노래", Studio.AudioMode.VOCAL, true);
		p.apply(command);
		assertThrows(IllegalStateException.class, () -> p.apply(command));
		var score = claim(2);
		second.state().phase = COMPLETE;
		p.parallel.merge(p, second);
		assertThrows(DomainException.class, () -> p.parallel.merge(p, second));
		assertTrue(p.cutReady(1));
		assertFalse(p.cutReady(0));
		assertEquals(SCORE, p.phase);
		score.state().phase = COMPLETE;
		p.parallel.merge(p, score);
		assertEquals(VIDEO, p.phase);
		first.state().phase = COMPLETE;
		p.parallel.merge(p, first);
		assertEquals(MIX, p.phase);
		assertNull(p.parallel);
		assertTrue(p.cutReady(0) && p.cutReady(1));
	}

	@Test void retriesOnlyFailedCutAndPreservesProviderCheckpoints() {
		p.apply(approve(true));
		var a = claim(0);
		var b = claim(1);
		a.state().error = "UNCERTAIN";
		b.state().phase = POLL_VIDEO;
		b.state().interactionId = "secret-job";
		p.parallel.merge(p, a);
		p.parallel.merge(p, b);
		assertTrue(View.from(p).cuts().getFirst().stopped());
		assertFalse(json.writeValueAsString(View.from(p)).contains("secret-job"));
		assertEquals(2, p.parallel.next());
		p.apply(new Production.Command(p.revision, "retry", "id", null, "수정", null, true));
		assertEquals(0, p.parallel.next());
		assertEquals("수정", p.plan.cuts().getFirst().prompt());
		assertEquals("secret-job", claim(1).state().interactionId);
	}

	@Test void noReferencesGoesStraightToReview() {
		var director = mock(ProductionDirector.class);
		when(director.plan(p)).thenReturn(p.plan);
		p.phase = PLAN;
		var worker = new ProductionWorker(mock(ProductionRepository.class), director, null, null, null, null, "");
		worker.run(new ProductionWork(UUID.randomUUID(), 1, p, "lease", false));
		assertEquals(REVIEW, p.phase);
	}
}
