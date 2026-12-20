package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalProviderFlowTest {
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final StudioReferences references = mock(StudioReferences.class);
	private final TravelDestinations destinations = mock(TravelDestinations.class);
	private final LocalArtwork artwork = mock(LocalArtwork.class);
	private final ScriptGenerator writer = mock(ScriptGenerator.class);
	private final LocalStoryboards local = mock(LocalStoryboards.class);
	private final OidcUser user = mock(OidcUser.class);
	private final UUID id = UUID.randomUUID();
	private final List<String> route = List.of("경복궁", "광화문", "서울숲");
	private final FlowIdeas.Idea card = new FlowIdeas.Idea(FlowIdeas.Kind.kind1, "서울 여행", "서울 산책", "도심을 걷다", null, route);
	private final Studio.Selection selection = new Studio.Selection(Studio.IdeaKind.kind1, card.title(), card.hook(),
			Studio.AudioMode.INSTRUMENTAL, route.reversed(), "첫 장면은 천천히");
	private StudioController controller;
	private LocalPhotoWorker worker;

	private Studio.Job job(Studio.Status status, String phase) {
		return new Studio.Job(id, card.topic(), status, status == null ? null : selection, null,
				List.of(), phase, "lease", null, null, null, status == null ? null : Studio.LOCAL_OPENAI, null);
	}

	@BeforeEach void setUp() {
		var flows = mock(FlowRepository.class);
		var users = mock(Users.class);
		when(user.getSubject()).thenReturn("owner");
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.findByIdAndOwner(id, 42L)).thenReturn(Optional.of(new FlowRepository.Flow(card.topic(), List.of(card))));
		when(writer.available()).thenReturn(true);
		when(writer.id()).thenReturn("openai");
		when(local.lookupEnabled()).thenReturn(true);
		when(local.instrumentalAvailable()).thenReturn(true);
		when(jobs.find(id, 42L)).thenReturn(Optional.of(job(null, null)));
		var providers = new StudioProviders(List.of(writer), List.of(), List.of(), "local", "local", "local");
		controller = new StudioController(jobs, users, flows, providers, mock(StudioFiles.class), references,
				Optional.of(local), destinations);
		worker = new LocalPhotoWorker(jobs, destinations, mock(PlacePhotos.class), mock(StudioFiles.class), references, providers, artwork);
	}

	@Test void explicitRequestUsesTheServerWriterAndVerifiedRouteOnlyOnce() {
		assertEquals(new Studio.Creation(true, true, false, null), controller.view(id, user).creation());
		when(jobs.requestScript(id, 42L, selection, Studio.LOCAL_OPENAI)).thenReturn(StudioRepository.ScriptRequest.QUEUED);
		when(jobs.find(id, 42L)).thenReturn(Optional.of(job(null, null))).thenReturn(Optional.of(job(Studio.Status.SCRIPT_PENDING, null)));
		var view = controller.script(id, user, selection, "openai");
		assertEquals(HttpStatus.ACCEPTED, view.getStatusCode());
		assertEquals("openai", view.getBody().creation().scriptSource());
		controller.script(id, user, selection, "openai");
		verify(jobs).requestScript(id, 42L, selection, Studio.LOCAL_OPENAI);
		verify(local, never()).create(any(), anyLong(), any());
	}

	@Test void providerCannotBeUsedForAnArbitraryStopOrWithAnUninstalledOption() {
		var outside = new Studio.Selection(selection.kind(), selection.title(), selection.hook(), selection.audioMode(),
				List.of("경복궁", "광화문", "임의 장소"));
		assertThrows(ResponseStatusException.class, () -> controller.script(id, user, outside, "openai"));
		assertThrows(ResponseStatusException.class, () -> controller.script(id, user, selection, "unknown"));
		when(local.instrumentalAvailable()).thenReturn(false);
		assertThrows(ResponseStatusException.class, () -> controller.script(id, user, selection, "openai"));
		when(writer.available()).thenReturn(false);
		assertFalse(controller.view(id, user).creation().openAiScript());
		assertThrows(ResponseStatusException.class, () -> controller.script(id, user, selection.withoutScore(), "openai"));
		verify(jobs, never()).requestScript(any(), anyLong(), any(), any());
		verify(local, never()).create(any(), anyLong(), any());
	}

	@Test void explicitBasicAndLegacyRequestsSkipTheProvider() {
		controller.script(id, user, selection, "local");
		verify(local).create(any(), eq(42L), eq(selection));
		controller.script(id, user, selection);
		verify(local).create(any(), eq(42L), eq(selection.withoutScore()));
		verify(jobs, never()).requestScript(any(), anyLong(), any(), any());
	}

	@Test void lockRechecksTheSavedOrderForCloudAndAllowedChangesForLocal() {
		var json = new ObjectMapper();
		var repo = new StudioRepository(null, json, null);
		var cards = json.writeValueAsString(new FlowIdeas(List.of(card,
				new FlowIdeas.Idea(FlowIdeas.Kind.kind2, card.topic(), "햇살", "해 질 무렵", null),
				new FlowIdeas.Idea(FlowIdeas.Kind.kind3, card.topic(), "바람", "아침", null))));
		assertFalse(repo.matchesCard(selection, cards, "openai"));
		assertTrue(repo.matchesCard(selection, cards, Studio.LOCAL_OPENAI));
	}

	@Test void checkpointPrecedesPhotoWorkAndKeepsTheOriginalThirtySecondTiming() throws Exception {
		var job = job(Studio.Status.SCRIPT_PENDING, null);
		when(jobs.beginScriptSubmission(job)).thenReturn(true);
		var cuts = selection.itinerary().stream().map(place -> new Studio.DraftCut(place, place, "정면 전경", "천천히 전진", null, 10, false)).toList();
		when(writer.generate(eq(job.prompt()), eq(selection), any())).thenReturn(new Studio.Draft(card.title(), "도시의 밤", cuts));
		when(jobs.checkpointScript(eq(job), any(), eq("PHOTO_LOOKUP"))).thenReturn(true);
		when(artwork.complete(eq(id), any())).thenAnswer(call -> call.getArgument(1));
		worker.prepare(job);
		var order = inOrder(jobs, writer, artwork);
		order.verify(jobs).beginScriptSubmission(job);
		order.verify(writer).generate(eq(job.prompt()), eq(selection), any());
		var draft = ArgumentCaptor.forClass(Studio.Script.class);
		order.verify(jobs).checkpointScript(eq(job), draft.capture(), eq("PHOTO_LOOKUP"));
		order.verify(artwork).complete(id, draft.getValue());
		order.verify(jobs).finish(job, Studio.Status.SCRIPT_PENDING, draft.getValue(), "PHOTO_LOOKUP", 0);
		assertEquals(30, draft.getValue().cuts().getLast().endSecond());
		assertEquals("도시의 밤", draft.getValue().musicStyle());
		assertEquals(selection.itinerary(), draft.getValue().cuts().stream().map(Studio.Cut::place).toList());
	}

	@Test void neverResubmitsAnUncertainScriptOrSubstitutesAnUnrequestedDraft() {
		var job = job(Studio.Status.SCRIPT_PENDING, "SCRIPT_SUBMITTING");
		worker.prepare(job);
		verify(jobs).finish(job, Studio.Status.SCRIPT_FAILED, null, "SCRIPT_RESPONSE_UNCERTAIN", 0);
		verify(writer, never()).generate(any(), any(), any());
		verifyNoInteractions(artwork);
	}
}
