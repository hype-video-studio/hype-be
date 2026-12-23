package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.List;

import okhttp3.Request;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalTravelTransportTest {
	private static final String CHAT = "https://api.openai.com/v1/chat/completions";
	private final LocalTravelTransport transport = new LocalTravelTransport(Duration.ofSeconds(1));
	private final ProxySelector policy = mock(ProxySelector.class);

	private Request post(String address) {
		return new Request.Builder().url(address).post(RequestBody.create("{}", null)).build();
	}

	@Test void presentsFullChatUriToTheLauncherAndHonorsItsDenialBeforeConnecting() {
		var denied = new IllegalStateException("Blocked by the launcher");
		when(policy.select(URI.create(CHAT))).thenThrow(denied);
		assertSame(denied, assertThrows(IllegalStateException.class, () -> transport.send(post(CHAT), policy)));
		verify(policy).select(URI.create(CHAT));
		verifyNoMoreInteractions(policy);
	}

	@Test void rejectsEveryOtherDestinationAndVerbBeforeCheckingTheRoute() {
		for (String url : List.of("https://api.openai.com/", "https://api.openai.com/v1/images/generations",
				"https://api.openai.com/v1/responses", CHAT + "?extra=1", CHAT + "#part", CHAT + "/",
				CHAT.replace("https:", "http:"), CHAT.replace(".com/", ".com:8000/"),
				CHAT.replace("api.", "user@api."), CHAT.replace(".com/", ".com.invalid/"))) {
			assertThrows(IOException.class, () -> transport.send(post(url), policy));
		}
		var get = new Request.Builder().url(CHAT).get().build();
		assertThrows(IOException.class, () -> transport.send(get, policy));
		verifyNoInteractions(policy);
	}

	@Test void missingOrIndirectAuthorizationNeverDefaultsToAnExternalRequest() {
		assertThrows(IOException.class, () -> transport.send(post(CHAT), null));
		when(policy.select(URI.create(CHAT))).thenReturn(List.of());
		assertThrows(IOException.class, () -> transport.send(post(CHAT), policy));
		when(policy.select(URI.create(CHAT))).thenReturn(List.of(new Proxy(Proxy.Type.HTTP,
				java.net.InetSocketAddress.createUnresolved("test.invalid", 8080))));
		assertThrows(IOException.class, () -> transport.send(post(CHAT), policy));
	}
}
