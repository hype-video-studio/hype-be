package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import javax.net.SocketFactory;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** The private studio launcher authorizes complete URLs, whereas OkHttp normally asks about the origin only. */
@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
@ConditionalOnProperty(name = "studio.local-photos.enabled", havingValue = "true")
public final class LocalTravelTransport implements OpenAiHttpClientBuilderCustomizer {
	private static final URI CHAT = URI.create("https://api.openai.com/v1/chat/completions");
	private final OkHttpClient client;

	public LocalTravelTransport(@Value("${spring.ai.openai.timeout:60s}") Duration timeout) {
		client = new OkHttpClient.Builder().callTimeout(timeout).readTimeout(timeout).writeTimeout(timeout)
				.proxy(Proxy.NO_PROXY).socketFactory(new DirectSockets())
				.retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build();
	}

	@Override
	public void customize(SpringAiOpenAiHttpClient.Builder builder) {
		builder.interceptor(chain -> send(chain.request(), ProxySelector.getDefault()));
	}

	Response send(Request request, ProxySelector policy) throws IOException {
		var uri = request.url().uri();
		if (!"POST".equals(request.method()) || !CHAT.equals(uri) || policy == null)
			throw new IOException("Travel writing endpoint not permitted");
		if (!List.of(Proxy.NO_PROXY).equals(policy.select(uri))) throw new IOException("Travel writing route unavailable");
		return client.newCall(request).execute();
	}

	// OkHttp calls createSocket(), then connects to the request host. A plain Socket() would ask
	// the JVM a second time using socket://host:443, losing the authorized HTTPS path again.
	private static final class DirectSockets extends SocketFactory {
		@Override public Socket createSocket() { return new Socket(Proxy.NO_PROXY); }
		@Override public Socket createSocket(String host, int port) throws IOException { throw new IOException(); }
		@Override public Socket createSocket(InetAddress host, int port) throws IOException { throw new IOException(); }
		@Override public Socket createSocket(String host, int port, InetAddress bind, int local) throws IOException { throw new IOException(); }
		@Override public Socket createSocket(InetAddress host, int port, InetAddress bind, int local) throws IOException { throw new IOException(); }
	}
}
