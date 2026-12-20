package com.trendswhat.hypebe.flow.controller;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.LocalPlaces;
import com.trendswhat.hypebe.flow.service.LocalPlaceSearch;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalGalleryControllerTest {
	private final FlowRepository flows = mock(FlowRepository.class);
	private final LocalPlaceSearch search = mock(LocalPlaceSearch.class);
	private final Users users = mock(Users.class);
	private final OidcUser user = mock(OidcUser.class);
	private final LocalGalleryController controller = new LocalGalleryController(mock(LocalPlaces.class), search, flows, users);
	private final UUID id = UUID.randomUUID();

	@Test
	void onlyTheOwnerCanReadSuggestionsAndSearchDoesNotGenerateIdeas() {
		when(user.getSubject()).thenReturn("travel");
		when(users.idForSubject("travel")).thenReturn(91L);
		assertEquals(404, assertThrows(ResponseStatusException.class,
				() -> controller.options(id, user, "서울")).getStatusCode().value());
		verifyNoInteractions(search);
		when(flows.findByIdAndOwner(id, 91L)).thenReturn(Optional.of(new FlowRepository.Flow("경주", null)));
		var results = List.of(new LocalPlaceSearch.Option("경주 황리단길", "경주", null));
		when(search.find(null, "황리단길")).thenReturn(results);
		var result = controller.options(id, user, "황리단길");
		assertEquals(results, result.getBody());
		assertEquals("no-store", result.getHeaders().getCacheControl());
		verify(flows, times(2)).findByIdAndOwner(id, 91L);
		verifyNoMoreInteractions(flows);
	}

	@Test
	void rejectsOversizedQueriesAndUnrelatedInstructions() {
		for (var q : List.of("가".repeat(101), "코드 작성", "https://example.invalid/photo"))
			assertEquals(400, assertThrows(ResponseStatusException.class,
					() -> controller.options(id, user, q)).getStatusCode().value());
		verifyNoInteractions(search, flows);
	}
}
