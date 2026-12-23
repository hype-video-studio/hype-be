package com.trendswhat.hypebe.studio.service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

public final class StudioHttp {
	public static RestClient.Builder client(Duration timeout) {
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
		factory.setReadTimeout(timeout);
		return RestClient.builder().requestFactory(factory);
	}

	static int retryAfter(RestClientResponseException error) {
		var headers = error.getResponseHeaders();
		var header = headers == null ? null : headers.getFirst("Retry-After");
		if (header == null) return 0;
		try {
			return (int) Math.clamp(Long.parseLong(header.strip()), 0L, 3600L);
		} catch (NumberFormatException ignored) {
			try {
				var retry = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
				return (int) Math.clamp(Duration.between(Instant.now(), retry).toSeconds(), 0L, 3600L);
			} catch (DateTimeParseException invalid) {
				return 0;
			}
		}
	}

	private StudioHttp() {}
}
