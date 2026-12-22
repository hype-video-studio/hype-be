package com.trendswhat.hypebe.studio.controller;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MusicGenerator;
import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.domain.StudioRedo;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.AgnesVideoGenerator;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioProviders;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioReferences;
import com.trendswhat.hypebe.studio.service.StudioScriptService;
import com.trendswhat.hypebe.studio.service.StudioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;

import static com.trendswhat.hypebe.studio.domain.Studio.AssetStatus.READY;
import static com.trendswhat.hypebe.studio.domain.Studio.AssetStatus.WAITING;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StudioRedoTest {
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final StudioFiles files = mock(StudioFiles.class);
	private final MediaGenerator media = mock(MediaGenerator.class);
	private final UserRepository users = mock(UserRepository.class);
	private final Principal user = mock(Principal.class);
	private final UUID flow = UUID.randomUUID();
	private final Studio.Selection selection = new Studio.Selection("story", "서울", "여행", Studio.AudioMode.SILENT);
	private final Studio.Script script = new Studio.Script("서울", null, IntStream.range(0, 3).mapToObj(index ->
			new Studio.Cut("컷 " + index, "서울", "장면", "움직임", null,
					new Studio.Photo("https://tong.visitkorea.or.kr/" + (index == 1 ? 0 : index), "https://example.com", "사진", "CC0"),
					index * 10, (index + 1) * 10, index == 1)).toList());
	@TempDir Path temp;
	private StudioVideoController controller;

	@BeforeEach
	void setUp() throws Exception {
		when(user.getName()).thenReturn("owner");
		when(users.idForSubject("owner")).thenReturn(42L);
		when(media.id()).thenReturn(AgnesVideoGenerator.ID);
		when(media.available()).thenReturn(true);
		when(media.minimumSeconds()).thenReturn(4);
		when(media.maximumSeconds()).thenReturn(12);
		when(media.maximumReferences()).thenReturn(5);
		var providers = new StudioProviders(List.of(), List.of(media), List.of(), "openai", "agnes", "ace-step");
		controller = new StudioVideoController(new AuthService(users), new StudioVideoService(jobs, providers, files, mock(StudioReferences.class),
				java.util.Optional.empty(), mock(TravelDestinations.class),
				new StudioQueries(jobs, providers, files, java.util.Optional.empty())));
		var image = Files.writeString(temp.resolve("reference.jpg"), "saved reference");
		when(files.photo(eq(flow), any())).thenReturn(image);
		when(files.video(flow, null)).thenReturn(Files.writeString(temp.resolve("video.mp4"), "old video"));
		when(files.hasStoredAsset(eq(flow), any())).thenReturn(true);
	}

	@Test
	void scriptsUseTheChosenSavedItineraryRatherThanClientProvidedPlaces() {
		var flows = mock(FlowRepository.class);
		var writer = mock(ScriptGenerator.class);
		when(writer.id()).thenReturn("openai");
		when(writer.available()).thenReturn(true);
		var providers = new StudioProviders(List.of(writer), List.of(media), List.of(), "openai", "agnes", "ace-step");
		var studio = new StudioScriptController(new AuthService(users), new StudioScriptService(jobs, flows, providers, mock(StudioReferences.class),
				java.util.Optional.empty(), mock(TravelDestinations.class),
				new StudioQueries(jobs, providers, files, java.util.Optional.empty())));
		var stops = List.of("부산 용두산공원", "광안리해수욕장", "태종대");
		var card = new FlowIdeas.Idea("idea-1", "부산 여행", "부산의 하루", "세 곳을 따라가는 영상", null, stops);
		var requested = new Studio.Selection("idea-1", card.title(), card.hook(), Studio.AudioMode.SILENT, List.of("다른 장소"));
		var verified = new Studio.Selection(requested.ideaId(), requested.title(), requested.hook(), requested.audioMode(), stops);
		var initial = job(List.of(), null, null, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(initial));
		when(flows.findByIdAndOwner(flow, 42L)).thenReturn(Optional.of(new Flow("부산 홍보영상", List.of(card))));
		when(jobs.requestScript(flow, 42L, verified, "openai")).thenReturn(StudioRepository.ScriptRequest.QUEUED);

		assertEquals(HttpStatus.ACCEPTED, studio.script(flow, user, requested, null).getStatusCode());
		verify(jobs).requestScript(flow, 42L, verified, "openai");
	}

	@Test
	void refusesMissingOrChangedSavedCardsBeforeReservingAnyUsage() {
		var flows = mock(FlowRepository.class);
		var providers = mock(StudioProviders.class);
		var studio = new StudioScriptController(new AuthService(users), new StudioScriptService(jobs, flows, providers, mock(StudioReferences.class),
				Optional.empty(), mock(TravelDestinations.class),
				new StudioQueries(jobs, providers, files, Optional.empty())));
		var card = new FlowIdeas.Idea("idea-1", "서울", "서울의 하루", "돌담길을 따라", null);
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(job(List.of(), null, null, null, List.of())));
		when(flows.findByIdAndOwner(flow, 42L)).thenReturn(Optional.of(new Flow("서울 여행", List.of(card))));
		var altered = new Studio.Selection("idea-1", card.title(), "다른 내용", Studio.AudioMode.SILENT);
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> studio.script(flow, user, altered, null)).reason());
		when(flows.findByIdAndOwner(flow, 42L)).thenReturn(Optional.of(new Flow("서울 여행", null)));
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> studio.script(flow, user, altered, null)).reason());
		verifyNoInteractions(providers);
		verify(jobs, never()).requestScript(any(), anyLong(), any(), anyString());
	}

	@Test
	void replacesTheLinkedSegmentsAndKeepsTheUnselectedClip() {
		var assets = existing(AgnesVideoGenerator.ID);
		var original = job(assets, Studio.Status.COMPLETE, null, null, List.of());
		var attempt = UUID.randomUUID();
		var published = UUID.randomUUID();
		var replaces = List.of(0, 1);
		var pendingAssets = List.of(
				Studio.Asset.waiting(AgnesVideoGenerator.ID, assets.get(0).segment()),
				Studio.Asset.waiting(AgnesVideoGenerator.ID, assets.get(1).segment()),
				assets.get(2));
		var pending = job(pendingAssets, Studio.Status.VIDEO_PENDING, attempt, published, replaces);
		var old = new Studio.Version(published, true, selection, script, assets, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(original))
				.thenReturn(Optional.of(pending));
		when(jobs.versions(flow)).thenReturn(List.of(old));
		when(jobs.requestReplacement(eq(original), eq(42L), eq(attempt), any(), eq(pendingAssets), eq(replaces)))
				.thenReturn(true);

		var request = new StudioVideoDtos.RedoRequest(attempt, null, null, AgnesVideoGenerator.ID, 1, 2);
		var view = controller.redo(flow, user, request).getBody();
		assertNotNull(view);
		assertEquals(List.of(WAITING, WAITING, READY), view.videoPlan().segmentStatuses());
		assertEquals(replaces, view.renders().replacedSegments());
		assertEquals(published, view.renders().published());
		assertEquals(20, view.renders().plan().clips().get(1).work().seconds());
		assertEquals(20, view.videoPlan().newWork().seconds());

		assertEquals(HttpStatus.ACCEPTED, controller.redo(flow, user, request).getStatusCode());
		verify(jobs, times(1)).requestReplacement(eq(original), eq(42L), eq(attempt), any(), eq(pendingAssets), eq(replaces));
	}

	@Test
	void anIndependentCutExposesOnlyItsOwnRegenerationDuration() {
		var base = new Studio.Version(null, true, selection, script, existing(AgnesVideoGenerator.ID), null, List.of());
		var choice = StudioRedo.clips(base, media).getLast();
		assertEquals(List.of(2), choice.segments());
		assertEquals(List.of(2), choice.cuts());
		assertEquals(10, choice.work().seconds());
		assertNull(choice.work().estimatedUsd());
	}

	@Test
	void blocksPartialReplacementIfItWouldKeepADifferentModel() {
		var original = job(existing("another-provider"), Studio.Status.COMPLETE, null, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(original));
		var request = new StudioVideoDtos.RedoRequest(UUID.randomUUID(), null, null, AgnesVideoGenerator.ID, 1, 2);
		var failure = assertThrows(DomainException.class, () -> controller.redo(flow, user, request));
		assertEquals(DomainException.Reason.PROCESSING_FAILED, failure.reason());
		verify(jobs, never()).requestReplacement(any(), anyLong(), any(), any(), anyList(), anyList());
		assertNotNull(controller.view(flow, user).renders().plan().fullRequests());
	}

	@Test
	void blocksSubmissionWhenTheConfirmedProviderDiffersFromTheCurrentProvider() {
		var original = job(existing(AgnesVideoGenerator.ID), Studio.Status.COMPLETE, null, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(original));
		var request = new StudioVideoDtos.RedoRequest(UUID.randomUUID(), null, null, "provider-shown-earlier", null, 3);
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> controller.redo(flow, user, request)).reason());
		verify(jobs, never()).requestReplacement(any(), anyLong(), any(), any(), anyList(), anyList());
	}

	@Test
	void aFullReplacementCreatesFreshAssetsOnlyForTheSelectedProvider() {
		var original = job(existing("another-provider"), Studio.Status.COMPLETE, null, null, List.of());
		var base = new Studio.Version(null, true, selection, script, original.assets(), null, List.of());
		var newAssets = StudioRedo.full(base, media).stream()
				.map(segment -> Studio.Asset.waiting(AgnesVideoGenerator.ID, segment)).toList();
		var attempt = UUID.randomUUID();
		var published = UUID.randomUUID();
		var replaced = IntStream.range(0, newAssets.size()).boxed().toList();
		var pending = job(newAssets, Studio.Status.VIDEO_PENDING, attempt, published, replaced);
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(original))
				.thenReturn(Optional.of(pending));
		when(jobs.versions(flow)).thenReturn(List.of(new Studio.Version(published, true, selection, script,
				original.assets(), null, List.of())));
		when(jobs.requestReplacement(original, 42L, attempt, base, newAssets, replaced)).thenReturn(true);
		assertEquals(HttpStatus.ACCEPTED, controller.redo(flow, user,
				new StudioVideoDtos.RedoRequest(attempt, null, null, AgnesVideoGenerator.ID, null, newAssets.size())).getStatusCode());
		verify(jobs).requestReplacement(original, 42L, attempt, base, newAssets, replaced);
	}

	@Test
	void refusesAnApprovalOfAnOlderVideoQuote() {
		var draft = job(List.of(), Studio.Status.REVIEW, null, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(draft));
		when(media.estimateUsd(30)).thenReturn(new java.math.BigDecimal("1.50"), new java.math.BigDecimal("1.60"));

		var first = controller.view(flow, user);
		assertEquals(AgnesVideoGenerator.ID, first.videoPlan().provider());
		assertEquals(30, first.videoPlan().newWork().seconds());
		var failure = assertThrows(DomainException.class, () -> controller.createVideo(flow, user,
				new StudioVideoDtos.VideoRequest(true, first.videoRevision())));
		assertEquals(DomainException.Reason.CONFLICT, failure.reason());
		verify(jobs, never()).requestVideo(any(), anyLong(), anyList());
	}

	@Test
	void includesNewMusicInTheQuoteAndRejectsAnApprovalAfterThePriceChanges() {
		var music = mock(MusicGenerator.class);
		when(music.id()).thenReturn("ace-step");
		when(music.estimateUsd(30)).thenReturn(new BigDecimal("0.0444"), new BigDecimal("0.075"), null);
		when(media.estimateUsd(30)).thenReturn(new BigDecimal("1.50"));
		var providers = new StudioProviders(List.of(), List.of(media), List.of(music), "openai", "agnes", "ace-step");
		var studio = new StudioVideoController(new AuthService(users), new StudioVideoService(jobs, providers, files, mock(StudioReferences.class),
				java.util.Optional.empty(), mock(TravelDestinations.class),
				new StudioQueries(jobs, providers, files, java.util.Optional.empty())));
		var audio = new Studio.Selection(selection.ideaId(), selection.title(), selection.hook(), Studio.AudioMode.INSTRUMENTAL);
		var draft = new Studio.Job(flow, "서울", Studio.Status.REVIEW, audio, script, List.of(), null, null, null,
				"{}", "[]", "openai", "{}");
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(draft));

		var quote = studio.view(flow, user);
		assertEquals(new BigDecimal("1.5444"), quote.videoPlan().estimatedTotalUsd());
		assertEquals(music.id(), quote.videoPlan().newAudio().provider());
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class, () -> studio.createVideo(flow, user,
				new StudioVideoDtos.VideoRequest(true, quote.videoRevision()))).reason());
		verify(jobs, never()).requestVideo(any(), anyLong(), anyList());

		var unknown = studio.view(flow, user).videoPlan();
		assertNotNull(unknown.newAudio());
		assertNull(unknown.estimatedTotalUsd());
	}

	@Test
	void retryingAnUnpublishedFailureUsesTheNewProviderPlan() {
		var failedAssets = existing("previous-provider");
		var failed = job(failedAssets, Studio.Status.VIDEO_FAILED, null, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(failed));
		var view = controller.view(flow, user);
		assertTrue(view.videoPlan().segmentStatuses().isEmpty());
		var assets = view.videoPlan().segments().stream()
				.map(segment -> Studio.Asset.waiting(AgnesVideoGenerator.ID, segment)).toList();
		var pending = job(assets, Studio.Status.VIDEO_PENDING, null, null, List.of());
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(failed))
				.thenReturn(Optional.of(pending));
		when(jobs.requestVideo(failed, 42L, assets)).thenReturn(true);

		assertEquals(HttpStatus.ACCEPTED, controller.createVideo(flow, user,
				new StudioVideoDtos.VideoRequest(true, view.videoRevision())).getStatusCode());
		verify(jobs).requestVideo(failed, 42L, assets);
	}

	@Test
	void onlyCompletedUnversionedProjectsCanEditWithoutAnExplicitSource() {
		var assets = existing(AgnesVideoGenerator.ID);
		var original = job(assets, Studio.Status.COMPLETE, null, null, List.of());
		var source = StudioQueries.pictureSource(jobs, original, null);
		assertTrue(source.legacy());
		assertNull(source.mediaId());
		assertEquals(script, source.script());

		var id = UUID.randomUUID();
		var published = job(assets, Studio.Status.COMPLETE, id, id, List.of());
		var pending = job(assets, Studio.Status.VIDEO_PENDING, id, null, List.of());
		for (var project : List.of(published, pending)) {
			assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
					() -> StudioQueries.pictureSource(jobs, project, null)).reason());
		}
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> StudioQueries.pictureSource(jobs, published, UUID.randomUUID())).reason());
	}

	@Test
	void servesOldPlaybackAndThePreviewIndependentlyUntilPublished() throws Exception {
		var assets = existing(AgnesVideoGenerator.ID);
		var oldId = UUID.randomUUID();
		var newId = UUID.randomUUID();
		var old = new Studio.Version(oldId, true, selection, script, assets, null, List.of());
		var replacement = new Studio.Version(newId, false, selection, script, assets, null, List.of(2));
		var waiting = job(assets, Studio.Status.VIDEO_PENDING, newId, oldId, List.of(2));
		var ready = job(assets, Studio.Status.COMPLETE, newId, oldId, List.of(2));
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(waiting))
				.thenReturn(Optional.of(ready));
		when(jobs.versions(flow)).thenReturn(List.of(old, replacement));
		when(jobs.findVersion(flow, oldId)).thenReturn(Optional.of(old));
		when(jobs.findVersion(flow, newId)).thenReturn(Optional.of(replacement));
		when(files.video(flow, newId)).thenReturn(Files.writeString(temp.resolve("video-" + newId + ".mp4"), "new video"));

		assertEquals("old video", contents(controller.video(flow, user, false, null).getBody()));
		assertEquals("new video", contents(controller.video(flow, user, false, newId).getBody()));
		assertEquals("old video", contents(controller.video(flow, user, false, null).getBody()));

		when(jobs.publish(ready, 42L, newId)).thenReturn(true);
		when(jobs.find(flow, 42L)).thenReturn(Optional.of(ready))
				.thenReturn(Optional.of(job(assets, Studio.Status.COMPLETE, newId, newId, List.of(2))));
		assertEquals(newId, controller.publishVersion(flow, newId, user).renders().published());
		assertEquals("new video", contents(controller.video(flow, user, false, null).getBody()));
		assertEquals("old video", contents(controller.video(flow, user, false, oldId).getBody()));
	}

	private static String contents(Resource resource) throws Exception {
		assertNotNull(resource);
		return Files.readString(resource.getFile().toPath());
	}

	private Studio.Job job(List<Studio.Asset> assets, Studio.Status status, UUID attempt, UUID published,
			List<Integer> replaced) {
		return new Studio.Job(flow, "서울", status, selection, script, assets, null, null, null,
				"{}", "[]", "openai", "{}", attempt, published, replaced);
	}

	private static List<Studio.Asset> existing(String provider) {
		return IntStream.range(0, 3).mapToObj(index -> {
			var segment = new Studio.Segment(index * 10, (index + 1) * 10, 10,
					List.of(new Studio.Shot(index, 0, 10)));
			return Studio.Asset.waiting(provider, segment).withStatus(READY, "original-" + index, null).stored("sha-" + index);
		}).toList();
	}
}
