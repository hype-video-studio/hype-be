package com.trendswhat.hypebe.studio;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

final class StudioHttp {
	static RestClient.Builder client(Duration timeout) {
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
		factory.setReadTimeout(timeout);
		return RestClient.builder().requestFactory(factory);
	}

	private StudioHttp() {}
}
