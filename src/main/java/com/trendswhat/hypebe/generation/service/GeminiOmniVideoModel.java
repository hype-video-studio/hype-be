package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioHttp;
import org.springframework.ai.model.AbstractResponseMetadata;
import org.springframework.ai.model.Model;
import org.springframework.ai.model.ModelOptions;
import org.springframework.ai.model.ModelRequest;
import org.springframework.ai.model.ModelResponse;
import org.springframework.ai.model.ModelResult;
import org.springframework.ai.model.ResponseMetadata;
import org.springframework.ai.model.ResultMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

/** The initial Google response contains a temporary file. Only its validated file ID is persisted. */
@Component
public class GeminiOmniVideoModel implements Model<GeminiOmniVideoModel.Request, GeminiOmniVideoModel.Receipt> {
	private static final String MODEL = "gemini-omni-1.2-flash";
	private static final String API = "https://generativelanguage.googleapis.com/v1beta/";
	private static final String FILES = API + "files/";
	private static final Pattern TICKET = Pattern.compile("[a-zA-Z0-9_-]{1,100}");
	private static final Pattern INTERACTION = Pattern.compile("[a-zA-Z0-9_-][a-zA-Z0-9_.=-]{0,511}");
	private static final Pattern FILE_URI = Pattern.compile(
			"(?:https://generativelanguage\\.googleapis\\.com/(?:download/)?(?:v1beta|v1)/)?files/("
					+ TICKET.pattern() + ")(?::download\\?alt=media)?");
	private static final Pattern TOKEN = Pattern.compile("(?:AQ[.])?[a-zA-Z0-9_-]+");
	private final RestClient interactions;
	private final RestClient files;

	@Autowired
	GeminiOmniVideoModel() {
		// Shorter than the owning job's 240 second lock, including the connection timeout.
		this(StudioHttp.client(Duration.ofSeconds(200)).build(), StudioHttp.client(Duration.ofSeconds(60)).build());
	}

	GeminiOmniVideoModel(RestClient interactions, RestClient files) {
		this.interactions = interactions;
		this.files = files;
	}

	// Neither credentials nor signed download URLs are persisted in the project or returned to the UI.
	public static final class Key {
		private final String value;
		public Key(String value) {
			if (value == null || value.length() < 12 || value.length() > 350 || !TOKEN.matcher(value).matches()) throw new Unauthorized();
			this.value = value;
		}
		public void authorize(HttpHeaders headers) { headers.set("x-goog-api-key", value); }
		@Override public String toString() { return "[redacted]"; }
	}
	public record Instructions(String prompt, byte[] jpeg) {}
	public record Options(String resolution, int seconds) implements ModelOptions {
		Options(ExternalVideoPlan.Tier tier, int seconds) { this(tier.resolution, seconds); }
	}
	public record Request(Instructions getInstructions, Options getOptions, Key key) implements ModelRequest<Instructions> {
		@Override public String toString() { return "Gemini video request " + getOptions; }
	}
	static final class Metadata extends AbstractResponseMetadata implements ResultMetadata, ResponseMetadata {
		Metadata(Options options) {
			map.put("model", MODEL);
			map.put("resolution", options.resolution());
			map.put("seconds", options.seconds());
		}
	}
	record Ticket(String getOutput, Metadata getMetadata) implements ModelResult<String> {}
	record Receipt(Ticket getResult) implements ModelResponse<Ticket> {
		@Override public List<Ticket> getResults() { return List.of(getResult); }
		@Override public Metadata getMetadata() { return getResult.getMetadata(); }
	}

	public static final class Unauthorized extends RuntimeException {}
	public static final class Rejected extends RuntimeException {}
	static final class Uncertain extends RuntimeException {}
	public static final class NotReady extends RuntimeException {}

	public static final class Quota extends RuntimeException {}

	@Override
	public Receipt call(Request request) {
		return new Receipt(new Ticket(fileId(create(request, false)), new Metadata(request.getOptions())));
	}

	public String submit(Request request) {
		var response = create(request, true);
		String id = response == null ? "" : response.path("id").asString("");
		if (!INTERACTION.matcher(id).matches()) throw new Uncertain();
		return id;
	}

	public String poll(String id, Key key) {
		if (id == null || !INTERACTION.matcher(id).matches()) throw new IllegalArgumentException();
		var response = files.get().uri(URI.create(API + "interactions/" + id)).headers(key::authorize)
				.retrieve().body(JsonNode.class);
		if (response == null || !id.equals(response.path("id").asString(""))) throw new Uncertain();
		return switch (response.path("status").asString("")) {
			case "in_progress", "queued" -> throw new NotReady();
			case "completed" -> fileId(response);
			case "failed", "cancelled", "rejected" -> throw new Rejected();
			default -> throw new Uncertain();
		};
	}

	private JsonNode create(Request request, boolean background) {
		var input = request.getInstructions();
		var options = request.getOptions();
		if (options.resolution() == null || !List.of("360p", "720p", "1080p").contains(options.resolution())
				|| (input.jpeg() != null && (input.jpeg().length < 1 || input.jpeg().length > 2_000_000))
				|| input.prompt().isBlank() || input.prompt().length() > 1500
				|| options.seconds() < 3 || options.seconds() > 15) throw new Rejected();
		var body = Map.of("model", MODEL, "store", true,
				"input", input.jpeg() == null ? List.of(Map.of("type", "text", "text", input.prompt())) : List.of(
						Map.of("type", "image", "mime_type", "image/jpeg", "data", Base64.getEncoder().encodeToString(input.jpeg())),
						Map.of("type", "text", "text", input.prompt())),
				"response_format", Map.of("type", "video", "aspect_ratio", "9:16", "duration", options.seconds() + "s",
						"resolution", options.resolution(), "delivery", "uri"));
		if (background) {
			body = new java.util.HashMap<>(body);
			body.put("background", true);
		}
		try {
			return interactions.post().uri(URI.create(API + "interactions")).headers(request.key()::authorize)
					.contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
		} catch (RestClientResponseException error) {
			throw switch (error.getStatusCode().value()) {
				case 401, 403 -> new Unauthorized();
				case 400 -> error.getResponseBodyAsString().contains("API_KEY_INVALID") ? new Unauthorized() : new Rejected();
				case 404, 413, 422 -> new Rejected();
				case 429 -> new Quota();
				default -> new Uncertain();
			};
		} catch (RuntimeException error) {
			// A transport failure after a paid POST does not mean the request was rejected.
			throw new Uncertain();
		}
	}

	private static String fileId(JsonNode response) {
		if (response == null) throw new Uncertain();
		switch (response.path("status").asString("completed")) {
			case "completed" -> {}
			case "failed", "cancelled", "rejected" -> throw new Rejected();
			default -> throw new Uncertain();
		}
		// Interactions REST puts the video in model_output steps. Never use an input URI or follow a returned URL.
		for (var step : response.path("steps")) {
			if (!"model_output".equals(step.path("type").asString(""))) continue;
			for (var part : step.path("content")) {
				if (!"video".equals(part.path("type").asString("")) ||
						!"video/mp4".equals(part.path("mime_type").asString(""))) continue;
				var match = FILE_URI.matcher(part.path("uri").asString(""));
				if (match.matches()) return match.group(1);
			}
		}
		throw new Uncertain();
	}

	public void retrieve(String ticket, Key key, Path path) throws IOException {
		if (ticket == null || !TICKET.matcher(ticket).matches()) throw new Rejected();
		var file = FILES + ticket;
		JsonNode metadata;
		try {
			metadata = files.get().uri(URI.create(file)).headers(key::authorize).retrieve().body(JsonNode.class);
		} catch (RestClientResponseException error) {
			checkStatus(error.getStatusCode().value());
			throw new IOException("Result unavailable");
		}
		if (metadata == null) throw new IOException("Empty file response");
		switch (metadata.path("state").asString("")) {
			case "ACTIVE" -> {}
			case "PROCESSING" -> throw new NotReady();
			case "FAILED" -> throw new Rejected();
			default -> throw new IOException("Unknown file status");
		}
		if (!("files/" + ticket).equals(metadata.path("name").asString("files/" + ticket))
				|| !"video/mp4".equals(metadata.path("mimeType").asString("video/mp4"))) throw new Rejected();
		files.get().uri(URI.create(file + ":download?alt=media")).headers(key::authorize).exchange((request, response) -> {
			checkStatus(response.getStatusCode().value());
			var headers = response.getHeaders();
			var type = headers.getContentType();
			if (type == null || (!MediaType.valueOf("video/mp4").isCompatibleWith(type)
					&& !MediaType.APPLICATION_OCTET_STREAM.isCompatibleWith(type))
					|| headers.getContentLength() > StudioFiles.MAX_ASSET_BYTES) throw new Rejected();
			try (var input = response.getBody()) {
				StudioFiles.writeBounded(input, path, StudioFiles.MAX_ASSET_BYTES);
			}
			return null;
		});
	}

	private static void checkStatus(int status) throws IOException {
		switch (status) {
			case 200 -> {}
			case 401, 403 -> throw new Unauthorized();
			case 404, 410, 422 -> throw new Rejected();
			case 429 -> throw new Quota();
			default -> throw new IOException("File unavailable");
		}
	}
}
