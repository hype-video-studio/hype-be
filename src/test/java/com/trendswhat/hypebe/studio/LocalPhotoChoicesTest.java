package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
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
	private final OidcUser user = mock(OidcUser.class);
	private final Studio.Photo card = new Studio.Photo("urn:hype:card:test", null, "Hype", "장면 카드");
	private final Studio.Photo actual = new Studio.Photo("https://tong.visitkorea.or.kr/test.jpg", null, "한국관광공사", "공공누리 제1유형");
	private final StudioReferences.Choice saved = new StudioReferences.Choice(StudioFiles.photoKey(card), card);
	private final Studio.Cut cut = new Studio.Cut("첨성대", "경주 첨성대", "전경", "천천히", null, card, 0, 30, false);
	private final Studio.Job job = new Studio.Job(flow, "경주 여행", Studio.Status.REVIEW, null,
			new Studio.Script("경주", null, List.of(cut)), List.of(), null, null, null, "saved", null, "local", null);

	private StudioController controller() throws Exception {
		var users = mock(Users.class);
		when(user.getSubject()).thenReturn("owner");
		when(users.idForSubject("owner")).thenReturn(21L);
		when(jobs.find(flow, 21L)).thenReturn(Optional.of(job));
		when(studio.lookupEnabled()).thenReturn(true);
		when(studio.choices(job, 0)).thenReturn(List.of(saved));
		ReflectionTestUtils.setField(files, "root", tmp);
		var references = new StudioReferences(places, files, new ObjectMapper(), images);
		return new StudioController(jobs, users, mock(FlowRepository.class), mock(StudioProviders.class),
				files, references, Optional.of(studio), destinations);
	}

	@Test void listsActualPhotosBeforeCardsAndServesPreviewsFromTheRevisionCache() throws Exception {
		var endpoint = controller();
		when(places.candidates(cut.place())).thenAnswer(call -> Stream.of(actual, actual));
		doReturn(true).when(files).savePhoto(flow, actual);
		var file = files.photo(flow, 0, actual);
		Files.createDirectories(file.getParent());
		Files.write(file, StudioPhotoLinksTest.sample(400, 300).readAllBytes());
		var choices = endpoint.photoChoices(flow, 0, user);
		assertEquals(2, choices.size());
		assertEquals(actual.url(), choices.getFirst().photo().url());
		assertEquals(saved, choices.getLast());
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
		assertEquals(List.of(saved), endpoint.photoChoices(flow, 0, user));
		verifyNoInteractions(places, images, destinations);
		when(studio.lookupEnabled()).thenReturn(true);
		when(destinations.place(cut.place())).thenThrow(new TravelDestinations.Required());
		assertEquals(List.of(saved), endpoint.photoChoices(flow, 0, user));
		verifyNoInteractions(places, images);
	}

	@Test void checksOwnershipBeforeReadingChoices() throws Exception {
		var endpoint = controller();
		when(jobs.find(flow, 21L)).thenReturn(Optional.empty());
		assertThrows(ResponseStatusException.class, () -> endpoint.photoChoices(flow, 0, user));
		verifyNoInteractions(places, images, destinations);
	}
}
