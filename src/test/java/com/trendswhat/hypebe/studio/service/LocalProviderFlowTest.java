package com.trendswhat.hypebe.studio.service;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.controller.StudioScriptController;
import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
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
	private final Principal user = mock(Principal.class);
	private final UUID id = UUID.randomUUID();
	private final List<String> route = List.of("경복궁", "광화문", "서울숲");
	private final FlowIdeas.Idea card = new FlowIdeas.Idea("idea-1", "서울 여행", "서울 산책", "도심을 걷다", null, route);
	private final Studio.Selection selection = new Studio.Selection("idea-1", card.title(), card.hook(),
			Studio.AudioMode.INSTRUMENTAL, route.reversed(), "첫 장면은 천천히");
	private StudioScriptController controller;
	private StudioQueries queries;
	private LocalPhotoWorker worker;

	private Studio.Job job(Studio.Status status, String phase) {
		return new Studio.Job(id, card.topic(), status, status == null ? null : selection, null,
				List.of(), phase, "lease", null, null, null, status == null ? null : Studio.LOCAL_OPENAI, null);
	}

	@BeforeEach void setUp() {
		var flows = mock(FlowRepository.class);
		var users = mock(UserRepository.class);
		when(user.getName()).thenReturn("owner");
		when(users.idForSubject("owner")).thenReturn(42L);
		when(flows.findByIdAndOwner(id, 42L)).thenReturn(Optional.of(new Flow(card.topic(), List.of(card))));
		when(writer.available()).thenReturn(true);
		when(writer.id()).thenReturn("openai");
		when(local.lookupEnabled()).thenReturn(true);
		when(local.instrumentalAvailable()).thenReturn(true);
		when(jobs.find(id, 42L)).thenReturn(Optional.of(job(null, null)));
		var providers = new StudioProviders(List.of(writer), List.of(), List.of(), "local", "local", "local");
		queries = new StudioQueries(jobs, providers, mock(StudioFiles.class), Optional.of(local));
		controller = new StudioScriptController(new AuthService(users), new StudioScriptService(jobs, flows, providers, references,
				Optional.of(local), destinations, queries));
		worker = new LocalPhotoWorker(jobs, destinations, mock(PlacePhotos.class), mock(StudioFiles.class), references, providers, artwork);
	}

	@Test void explicitRequestUsesTheServerWriterAndVerifiedRouteOnlyOnce() {
		assertEquals(new StudioDtos.Creation(true, true, false, null), queries.view(id, 42L).creation());
		when(jobs.requestScript(id, 42L, selection, Studio.LOCAL_OPENAI)).thenReturn(StudioRepository.ScriptRequest.QUEUED);
		when(jobs.find(id, 42L)).thenReturn(Optional.of(job(null, null))).thenReturn(Optional.of(job(Studio.Status.SCRIPT_PENDING, null)));
		var view = controller.script(id, user, selection, "openai");
		assertEquals(HttpStatus.ACCEPTED, view.getStatusCode());
		assertEquals("openai", view.getBody().creation().scriptSource());
		controller.script(id, user, selection, "openai");
		verify(jobs).requestScript(id, 42L, selection, Studio.LOCAL_OPENAI);
	}

	@Test void providerCannotBeUsedForAnArbitraryStopOrWithAnUninstalledOption() {
		var outside = new Studio.Selection(selection.ideaId(), selection.title(), selection.hook(), selection.audioMode(),
				List.of("경복궁", "광화문", "임의 장소"));
		assertEquals(DomainException.Reason.INVALID_ROUTE, assertThrows(DomainException.class,
				() -> controller.script(id, user, outside, "openai")).reason());
		assertThrows(DomainException.class, () -> controller.script(id, user, selection, "unknown"));
		when(local.instrumentalAvailable()).thenReturn(false);
		assertThrows(DomainException.class, () -> controller.script(id, user, selection, "openai"));
		when(writer.available()).thenReturn(false);
		assertFalse(queries.view(id, 42L).creation().openAiScript());
		assertThrows(DomainException.class, () -> controller.script(id, user, selection.withoutScore(), "openai"));
		verify(jobs, never()).requestScript(any(), anyLong(), any(), any());
	}

	@Test void oldTabsAndRemovedTemplateRequestsCannotTriggerGenerationOrCharges() {
		assertThrows(DomainException.class, () -> controller.script(id, user, selection, "local"));
		assertThrows(DomainException.class, () -> controller.script(id, user, selection, null));
		verify(jobs, never()).requestScript(any(), anyLong(), any(), any());
	}

	@Test void lockRechecksTheSavedOrderForCloudAndAllowedChangesForLocal() {
		var json = new ObjectMapper();
		var repo = new StudioRepository(null, json, null);
		var cards = json.writeValueAsString(new FlowIdeas(List.of(card,
				new FlowIdeas.Idea("idea-2", card.topic(), "햇살", "해 질 무렵", null),
				new FlowIdeas.Idea("idea-3", card.topic(), "바람", "아침", null))));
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
