package com.trendswhat.hypebe.youtube.controller;

import java.net.URI;
import java.security.Principal;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Session;
import com.trendswhat.hypebe.youtube.service.YouTubeService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpSession;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class YouTubeControllerTest {
	@Test
	void onlyTheOriginalSessionCanCompleteOAuthOnce() {
		var auth = mock(AuthService.class);
		var youtube = mock(YouTubeService.class);
		var controller = new YouTubeController(auth, youtube);
		var session = new MockHttpSession();
		Principal user = () -> "owner";
		when(auth.userId(user)).thenReturn(12L);
		var state = ArgumentCaptor.forClass(String.class);
		when(youtube.authorize(state.capture())).thenReturn(URI.create("https://accounts.google.com"));
		controller.connect(session);
		var challenge = state.getValue();
		assertFalse(challenge.isBlank());
		assertTrue(controller.callback(user, session, "wrong", "code").getBody().contains("window.close()"));
		controller.callback(user, new MockHttpSession(), challenge, "code");
		verify(youtube, never()).connect(any(), any());
		controller.callback(user, session, challenge, "code");
		controller.callback(user, session, challenge, "code");
		verify(youtube, times(1)).connect(new Session(12, session.getId()), "code");
	}
}
