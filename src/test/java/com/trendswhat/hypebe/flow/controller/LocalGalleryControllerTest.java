package com.trendswhat.hypebe.flow.controller;

import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.FlowIdeaService;
import com.trendswhat.hypebe.flow.service.FlowService;
import com.trendswhat.hypebe.flow.service.LocalPlaceSearch;
import com.trendswhat.hypebe.flow.service.LocalPlaces;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalGalleryControllerTest {
	private final FlowRepository flows = mock(FlowRepository.class);
	private final LocalPlaceSearch search = mock(LocalPlaceSearch.class);
	private final UserRepository users = mock(UserRepository.class);
	private final Principal user = mock(Principal.class);
	private final LocalGalleryController controller = new LocalGalleryController(mock(LocalPlaces.class), search,
			new FlowService(flows, mock(FlowIdeaService.class)), new AuthService(users));
	private final UUID id = UUID.randomUUID();

	@Test
	void onlyTheOwnerCanReadSuggestionsAndSearchDoesNotGenerateIdeas() {
		when(user.getName()).thenReturn("travel");
		when(users.idForSubject("travel")).thenReturn(91L);
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> controller.options(id, user, "서울")).reason());
		verifyNoInteractions(search);
		when(flows.findByIdAndOwner(id, 91L)).thenReturn(Optional.of(new Flow("경주", null)));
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
