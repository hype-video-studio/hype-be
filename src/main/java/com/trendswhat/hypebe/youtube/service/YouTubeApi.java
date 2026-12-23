package com.trendswhat.hypebe.youtube.service;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.service.StudioHttp;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

@Component
class YouTubeApi {
	private static final List<String> SCOPES = List.of("https://www.googleapis.com/auth/youtube.upload",
			"https://www.googleapis.com/auth/youtube.readonly");
	private static final String API = "https://www.googleapis.com";
	private final ClientRegistration google;
	private final String callback;
	private final RestClient http;

	@Autowired
	YouTubeApi(ClientRegistrationRepository clients) {
		this(clients.findByRegistrationId("google"), StudioHttp.client(Duration.ofMinutes(3)).build());
	}

	YouTubeApi(ClientRegistration google, RestClient http) {
		this.google = google;
		this.callback = URI.create(google.getRedirectUri()).resolve("/api/youtube/callback").toString();
		this.http = http;
	}

	URI authorize(String state) {
		return UriComponentsBuilder.fromUriString(google.getProviderDetails().getAuthorizationUri())
				.queryParam("response_type", "code").queryParam("client_id", google.getClientId())
				.queryParam("redirect_uri", callback).queryParam("scope", String.join(" ", SCOPES))
				.queryParam("prompt", "select_account").queryParam("state", state).build().encode().toUri();
	}

	YouTubeChannel exchange(String code) {
		var form = new LinkedMultiValueMap<String, String>();
		form.add("grant_type", "authorization_code");
		form.add("code", code);
		form.add("client_id", google.getClientId());
		form.add("client_secret", google.getClientSecret());
		form.add("redirect_uri", callback);
		var response = http.post().uri(google.getProviderDetails().getTokenUri())
				.contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(JsonNode.class);
		var token = response.path("access_token").asString("");
		var expires = Instant.now().plusSeconds(response.path("expires_in").asLong(0));
		if (token.isBlank() || !Arrays.asList(response.path("scope").asString("").split(" ")).containsAll(SCOPES))
			throw DomainException.invalid();
		var channels = http.get().uri(API + "/youtube/v3/channels?part=snippet&mine=true")
				.headers(h -> h.setBearerAuth(token)).retrieve().body(JsonNode.class);
		var title = channels.path("items").path(0).path("snippet").path("title").asString("");
		if (title.isBlank()) throw DomainException.invalid();
		return new YouTubeChannel(title, token, expires);
	}
}
