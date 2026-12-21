package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalPhotoChoicesTest {
	@TempDir Path tmp;
	private final UUID flow = UUID.randomUUID();
	private final StudioRepository jobs = mock(StudioRepository.class);
	private final TravelDestinations destinations = mock(TravelDestinations.class);
	private final LocalStoryboards studio = mock(LocalStoryboards.class);
	private final StudioFiles files = spy(new StudioFiles());
	private final PlacePhotos places = mock(PlacePhotos.class);
	private final ReferenceImageGenerator images = mock(ReferenceImageGenerator.class);
	private final Principal user = mock(Principal.class);
	private final Studio.Photo card = new Studio.Photo("urn:hype:card:test", null, "Hype", "장면 카드");
	private final Studio.Photo actual = new Studio.Photo("https://tong.visitkorea.or.kr/test.jpg", null, "한국관광공사", "공공누리 제1유형");
	private final StudioReferences.Choice saved = new StudioReferences.Choice(StudioFiles.photoKey(card), card);
	private final Studio.Cut cut = new Studio.Cut("첨성대", "경주 첨성대", "전경", "천천히", null, card, 0, 30, false);
	private final Studio.Job job = new Studio.Job(flow, "경주 여행", Studio.Status.REVIEW, null,
			new Studio.Script("경주", null, List.of(cut)), List.of(), null, null, null, "saved", null, "local", null);

	private StudioScriptController scripts;

	private StudioPhotoController controller() throws Exception {
		var users = mock(Users.class);
		when(user.getName()).thenReturn("owner");
		when(users.idForSubject("owner")).thenReturn(21L);
		when(jobs.find(flow, 21L)).thenReturn(Optional.of(job));
		when(studio.lookupEnabled()).thenReturn(true);
		when(studio.choices(job, 0)).thenReturn(List.of(saved));
		ReflectionTestUtils.setField(files, "root", tmp);
		var references = new StudioReferences(places, files, new ObjectMapper(), images);
		var providers = mock(StudioProviders.class);
		var queries = new StudioQueries(jobs, providers, files, Optional.of(studio));
		scripts = new StudioScriptController(jobs, users, mock(FlowRepository.class), providers, references,
				Optional.of(studio), destinations, queries);
		return new StudioPhotoController(jobs, users, files, references, Optional.of(studio), destinations, queries);
	}

	@Test void onlyOffersPhotographsAndServesTheirPreviewsFromTheRevisionCache() throws Exception {
		var endpoint = controller();
		when(places.candidates(cut.place())).thenAnswer(call -> Stream.of(actual, actual));
		doReturn(true).when(files).savePhoto(flow, actual);
		var file = files.photo(flow, actual);
		Files.createDirectories(file.getParent());
		Files.write(file, StudioPhotoLinksTest.sample(400, 300).readAllBytes());
		var choices = endpoint.photoChoices(flow, 0, user);
		assertEquals(1, choices.size());
		assertEquals(actual.url(), choices.getFirst().photo().url());
		assertThrows(ResponseStatusException.class, () -> endpoint.photoChoicePreview(flow, 0, saved.id(), user));
		var returned = endpoint.photoChoicePreview(flow, 0, choices.getFirst().id(), user);
		assertEquals(file, returned.getBody().getFile().toPath());
		assertEquals(choices, endpoint.photoChoices(flow, 0, user));
		assertThrows(ResponseStatusException.class, () -> endpoint.photoChoicePreview(flow, 0, "not-cached", user));
		verify(places, times(1)).candidates(cut.place());
		verifyNoInteractions(images);
	}

	@Test void noLookupForOfflineWorkspacesOrUnregisteredPlaces() throws Exception {
		var endpoint = controller();
		when(studio.lookupEnabled()).thenReturn(false);
		assertTrue(endpoint.photoChoices(flow, 0, user).isEmpty());
		verifyNoInteractions(places, images, destinations);
		when(studio.lookupEnabled()).thenReturn(true);
		when(destinations.place(cut.place())).thenThrow(new TravelDestinations.Required());
		assertTrue(endpoint.photoChoices(flow, 0, user).isEmpty());
		verifyNoInteractions(places, images);
	}

	@Test void quickChoicesNeverSearchOrGenerateAndDoNotReadOldTitleCards() throws Exception {
		var endpoint = controller();
		var path = files.photoChoices(flow, job.scriptRevision(), 0);
		Files.createDirectories(path.getParent());
		Files.writeString(path, new ObjectMapper().writeValueAsString(List.of(saved)));
		var menu = endpoint.savedPhotoChoices(flow, 0, user, mock(CsrfToken.class)).getBody();
		assertTrue(menu.choices().isEmpty());
		assertFalse(menu.generationAvailable());
		assertThrows(ResponseStatusException.class, () -> endpoint.photoChoicePreview(flow, 0, saved.id(), user));
		verifyNoInteractions(places, destinations);
		verify(images).available();
		verifyNoMoreInteractions(images);
	}

	@Test void explicitImageIsOneReusableAlternativeAndDoesNotChangeTheActiveScript() throws Exception {
		var endpoint = controller();
		when(images.available()).thenReturn(true);
		when(images.generate(cut)).thenReturn(StudioPhotoLinksTest.sample(420, 600).readAllBytes());
		when(jobs.reservePhotoChoice(job, 21L)).thenReturn(true);
		var request = new StudioPhotoController.PhotoChoiceRequest(job.scriptRevision());
		var result = endpoint.generatePhoto(flow, 0, user, request);
		assertEquals(Studio.PhotoOrigin.AI, result.photo().origin());
		assertEquals(result, endpoint.generatePhoto(flow, 0, user, request));
		var response = endpoint.savedPhotoChoices(flow, 0, user, mock(CsrfToken.class));
		assertEquals("no-store", response.getHeaders().getCacheControl());
		assertEquals(result.id(), response.getBody().alternativeId());
		assertEquals(List.of(result), response.getBody().choices());
		assertEquals(files.photo(flow, result.photo()), endpoint.photoChoicePreview(flow, 0, result.id(), user)
				.getBody().getFile().toPath());
		assertEquals(card, job.script().cuts().getFirst().photo());
		verify(images, times(1)).generate(cut);
		verify(jobs, times(1)).reservePhotoChoice(job, 21L);
		verify(jobs, never()).replacePhoto(any(), anyLong(), any(), anyInt(), anyBoolean());
		verifyNoInteractions(places);
	}

	@Test void refusesStaleUnconfiguredDisallowedAndOverBudgetGenerationsBeforeCharging() throws Exception {
		var endpoint = controller();
		var request = new StudioPhotoController.PhotoChoiceRequest(job.scriptRevision());
		assertEquals(409, assertThrows(ResponseStatusException.class, () -> endpoint.generatePhoto(flow, 0, user,
				new StudioPhotoController.PhotoChoiceRequest("stale"))).getStatusCode().value());
		assertEquals(503, assertThrows(ResponseStatusException.class,
				() -> endpoint.generatePhoto(flow, 0, user, request)).getStatusCode().value());
		verify(jobs, never()).reservePhotoChoice(any(), anyLong());
		when(images.available()).thenReturn(true);
		assertEquals(429, assertThrows(ResponseStatusException.class,
				() -> endpoint.generatePhoto(flow, 0, user, request)).getStatusCode().value());
		when(destinations.place(cut.place())).thenThrow(new TravelDestinations.Required());
		assertThrows(TravelDestinations.Required.class, () -> endpoint.generatePhoto(flow, 0, user, request));
		when(jobs.find(flow, 21L)).thenReturn(Optional.empty());
		assertEquals(404, assertThrows(ResponseStatusException.class,
				() -> endpoint.generatePhoto(flow, 0, user, request)).getStatusCode().value());
		verify(images, never()).generate(any());
	}

	@Test void twoTabsCannotSubmitTheSamePaidRequestAtOnce() throws Exception {
		var endpoint = controller();
		var request = new StudioPhotoController.PhotoChoiceRequest(job.scriptRevision());
		when(images.available()).thenReturn(true);
		when(jobs.reservePhotoChoice(job, 21L)).thenReturn(true);
		when(images.generate(cut)).thenAnswer(call -> {
			assertEquals(409, assertThrows(ResponseStatusException.class,
					() -> endpoint.generatePhoto(flow, 0, user, request)).getStatusCode().value());
			return StudioPhotoLinksTest.sample(420, 600).readAllBytes();
		});
		assertNotNull(endpoint.generatePhoto(flow, 0, user, request));
		verify(images).generate(cut);
		verify(jobs).reservePhotoChoice(job, 21L);
	}

	@Test void updatingLightReplacesOnlyAutomaticShotsAndNeverConfusesLinkingWithAMatchingTime() throws Exception {
		var endpoint = controller();
		var uploaded = Studio.Photo.local(Studio.PhotoOrigin.UPLOAD, "upload", "upload");
		var picked = new Studio.Photo("https://tong.visitkorea.or.kr/chosen.jpg", null, "관광공사", "공공누리").picked();
		var saved = editable(List.of(
				shot(0, "한낮", actual),
				shot(1, "야경", uploaded),
				shot(2, "낮", picked),
				shot(3, "낮", actual)), null);
		when(jobs.updateScriptAndPrepare(eq(saved), eq(21L), any())).thenReturn(true);
		scripts.editScript(flow, user, new Studio.ScriptEdit(saved.scriptRevision(), "경주", null, List.of(
				change("한낮", false), change("야경", true), change("야경", false), change("야경", false))));
		var captured = org.mockito.ArgumentCaptor.forClass(Studio.Script.class);
		verify(jobs).updateScriptAndPrepare(eq(saved), eq(21L), captured.capture());
		var updated = captured.getValue().cuts();
		assertEquals(actual, updated.get(0).photo());
		assertEquals(uploaded, updated.get(1).photo());
		assertEquals(picked, updated.get(2).photo());
		assertNull(updated.get(3).photo());
	}

	@Test void doesNotRequeueAnUncertainChargeWhenAnotherShotChanges() throws Exception {
		var endpoint = controller();
		var saved = editable(List.of(shot(0, "한낮", null), shot(1, "낮", actual), shot(2, "낮", actual.picked())),
				"IMAGE_RESPONSE_UNCERTAIN");
		when(jobs.updateScript(eq(saved), eq(21L), any())).thenReturn(true);
		scripts.editScript(flow, user, new Studio.ScriptEdit(saved.scriptRevision(), "경주", null, List.of(
				change("한낮", false), change("야경", false), change("낮", false))));
		verify(jobs, never()).updateScriptAndPrepare(any(), anyLong(), any());
		var captured = org.mockito.ArgumentCaptor.forClass(Studio.Script.class);
		verify(jobs).updateScript(eq(saved), eq(21L), captured.capture());
		assertTrue(saved.pendingImageDecision(captured.getValue()));
		assertNull(captured.getValue().cuts().get(1).photo());
		assertFalse(saved.pendingImageDecision(job.script()));
		verifyNoInteractions(images);
	}

	private Studio.Job editable(List<Studio.Cut> cuts, String error) {
		var selection = new Studio.Selection("story", "경주", "경주 야경", Studio.AudioMode.SILENT);
		var saved = new Studio.Job(flow, "경주 여행", Studio.Status.REVIEW, selection,
				new Studio.Script("경주", null, cuts), List.of(), error, null, null, "saved", null, "local", null);
		when(jobs.find(flow, 21L)).thenReturn(Optional.of(saved));
		when(studio.resolve(eq(flow), any())).thenAnswer(call -> call.getArgument(1));
		return saved;
	}

	private Studio.Cut shot(int i, String scene, Studio.Photo photo) {
		return new Studio.Cut("첨성대", "경주 첨성대", scene, "천천히", null, photo, i * 7, (i + 1) * 7, false);
	}

	private Studio.CutEdit change(String scene, boolean connected) {
		return new Studio.CutEdit("수정한 제목", "경주 첨성대", scene, "천천히", null, connected);
	}

	@Test void checksOwnershipBeforeReadingChoices() throws Exception {
		var endpoint = controller();
		when(jobs.find(flow, 21L)).thenReturn(Optional.empty());
		assertThrows(ResponseStatusException.class, () -> endpoint.photoChoices(flow, 0, user));
		verifyNoInteractions(places, images, destinations);
	}
}
