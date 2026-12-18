package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.ai.model.AbstractResponseMetadata;
import org.springframework.ai.model.Model;
import org.springframework.ai.model.ModelOptions;
import org.springframework.ai.model.ModelRequest;
import org.springframework.ai.model.ModelResponse;
import org.springframework.ai.model.ModelResult;
import org.springframework.ai.model.ResponseMetadata;
import org.springframework.ai.model.ResultMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

/** A Spring AI model that returns a queue receipt, without holding an HTTP request open during rendering. */
@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class KlingVideoModel implements Model<KlingVideoModel.Request, KlingVideoModel.Receipt> {
	private static final String QUEUE = "https://queue.fal.run/";
	private static final String REQUESTS = QUEUE + "fal-ai/kling-video/requests/";
	private static final Pattern TICKET = Pattern.compile("[a-zA-Z0-9_-]{8,100}");
	private static final Pattern TOKEN = Pattern.compile("[a-zA-Z0-9._:-]{12,350}");
	private final RestClient queue;
	private final RestClient assets;

	@Autowired
	KlingVideoModel() {
		this(StudioHttp.client(Duration.ofSeconds(40)).build(), StudioHttp.client(Duration.ofSeconds(80)).build());
	}

	KlingVideoModel(RestClient queue, RestClient assets) {
		this.queue = queue;
		this.assets = assets;
	}

	// Neither credentials nor signed download URLs are persisted in the project or returned to the UI.
	static final class Key {
		private final String value;
		Key(String value) {
			if (value == null || !TOKEN.matcher(value).matches()) throw new Unauthorized();
			this.value = value;
		}
		void authorize(HttpHeaders headers) { headers.set(HttpHeaders.AUTHORIZATION, "Key " + value); }
		@Override public String toString() { return "[redacted]"; }
	}
	record Instructions(String prompt, byte[] jpeg) {}
	record Options(ExternalVideoPlan.Tier tier, int seconds) implements ModelOptions {}
	record Request(Instructions getInstructions, Options getOptions, Key key) implements ModelRequest<Instructions> {
		@Override public String toString() { return "Kling request " + getOptions; }
	}
	static final class Metadata extends AbstractResponseMetadata implements ResultMetadata, ResponseMetadata {
		Metadata(Options options) {
			map.put("model", options.tier().endpoint);
			map.put("seconds", options.seconds());
		}
	}
	record Ticket(String getOutput, Metadata getMetadata) implements ModelResult<String> {}
	record Receipt(Ticket getResult) implements ModelResponse<Ticket> {
		@Override public List<Ticket> getResults() { return List.of(getResult); }
		@Override public Metadata getMetadata() { return getResult.getMetadata(); }
	}

	static final class Unauthorized extends RuntimeException {}
	static final class Rejected extends RuntimeException {}
	static final class Uncertain extends RuntimeException {}
	static final class NotReady extends RuntimeException {}

	@Override
	public Receipt call(Request request) {
		var input = request.getInstructions();
		var options = request.getOptions();
		if (input.jpeg().length < 1 || input.jpeg().length > 2_000_000 || input.prompt().isBlank()
				|| options.seconds() < 3 || options.seconds() > 15) throw new Rejected();
		var body = Map.of("prompt", input.prompt(),
				"start_image_url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(input.jpeg()),
				"duration", Integer.toString(options.seconds()), "generate_audio", false);
		try {
			var data = queue.post().uri(URI.create(QUEUE + options.tier().endpoint))
					.headers(request.key()::authorize)
					.header("X-Fal-No-Retry", "1").header("X-Fal-Store-IO", "0")
					.contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
			String id = data == null ? "" : data.path("request_id").asString("");
			if (!TICKET.matcher(id).matches()) throw new Uncertain();
			return new Receipt(new Ticket(id, new Metadata(options)));
		} catch (RestClientResponseException error) {
			throw switch (error.getStatusCode().value()) {
				case 401, 403 -> new Unauthorized();
				case 400, 402, 404, 413, 422, 429 -> new Rejected();
				default -> new Uncertain();
			};
		} catch (RuntimeException error) {
			// A transport failure after a POST does not mean the request was rejected.
			throw new Uncertain();
		}
	}

	void retrieve(String ticket, Key key, Path path) throws IOException {
		if (ticket == null || !TICKET.matcher(ticket).matches()) throw new Rejected();
		try {
			var status = read(REQUESTS + ticket + "/status", key);
			switch (status.path("status").asString("")) {
				case "COMPLETED" -> { if (status.hasNonNull("error")) throw new Rejected(); }
				case "IN_QUEUE", "IN_PROGRESS" -> throw new NotReady();
				default -> throw new Rejected();
			}
			var response = read(REQUESTS + ticket, key);
			var locator = response.path("video").path("url").asString("");
			if (!allowed(locator)) throw new IOException("Unexpected output host");
			// Use a separate, unauthenticated client. No credentials accompany CDN requests.
			StudioFiles.download(assets, URI.create(locator), path, StudioFiles.MAX_ASSET_BYTES);
		} catch (RestClientResponseException error) {
			if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) throw new Unauthorized();
			if (error.getStatusCode().value() == 422) throw new Rejected();
			throw new IOException("Result unavailable");
		}
	}

	private JsonNode read(String url, Key key) throws IOException {
		var data = queue.get().uri(URI.create(url)).headers(key::authorize).retrieve().body(JsonNode.class);
		if (data == null) throw new IOException("Empty queue response");
		return data;
	}

	static boolean allowed(String url) {
		try {
			var uri = URI.create(url);
			var host = uri.getHost();
			if (!"https".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null || uri.getPort() != -1
					|| uri.getFragment() != null || uri.getPath() == null || uri.getPath().contains("..")) return false;
			return host.equals("fal.media") || host.endsWith(".fal.media")
					|| host.equals("storage.googleapis.com") && uri.getPath().startsWith("/falserverless/");
		} catch (IllegalArgumentException invalid) { return false; }
	}
}
