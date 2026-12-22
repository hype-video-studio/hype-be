package com.trendswhat.hypebe.flow.service;

import java.net.URI;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The two writing steps use the same configured server-side OpenAI connection. */
@Component
public final class OpenAiTravelChat {
	private final ChatClient client;
	private final boolean available;

	public OpenAiTravelChat(ChatClient.Builder builder,
			@Value("${spring.ai.openai.chat.api-key:${spring.ai.openai.api-key}}") String key,
			@Value("${spring.ai.openai.chat.base-url:${spring.ai.openai.base-url}}") String baseUrl) {
		client = builder.build();
		available = !key.isBlank() && !key.equals("disabled") && isOfficialEndpoint(baseUrl);
	}

	public boolean available() { return available; }

	public ChatClient client() {
		if (!available) throw new IllegalStateException("OpenAI travel writing is not configured");
		return client;
	}

	public static boolean isOfficialEndpoint(String baseUrl) {
		try {
			var uri = URI.create(baseUrl);
			return "https".equalsIgnoreCase(uri.getScheme()) && "api.openai.com".equalsIgnoreCase(uri.getHost())
					&& (uri.getPort() == -1 || uri.getPort() == 443) && uri.getUserInfo() == null
					&& uri.getQuery() == null && uri.getFragment() == null
					&& ("/v1".equals(uri.getPath()) || "/v1/".equals(uri.getPath()));
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}
}
