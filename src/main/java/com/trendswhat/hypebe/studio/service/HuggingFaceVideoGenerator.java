package com.trendswhat.hypebe.studio.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.QueueFull;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.QuotaExhausted;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.Rejected;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.TaskFailed;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class HuggingFaceVideoGenerator implements MediaGenerator {
	static final String HOST = "lightricks-ltx-video-distilled.hf.space";
	private static final String ORIGIN = "https://" + HOST;
	private static final String ENDPOINT = "image_to_video";
	private static final String GENERATE = "/gradio_api/call/" + ENDPOINT;
	private final StudioFiles files;
	private final ObjectMapper json;
	private final RestClient api;

	HuggingFaceVideoGenerator(StudioFiles files, ObjectMapper json, @Value("${studio.hugging-face.token}") String token) {
		this.files = files;
		this.json = json;
		var client = StudioHttp.client(Duration.ofMinutes(3)).baseUrl(ORIGIN).defaultHeader("Origin", ORIGIN);
		if (!token.isBlank()) client.defaultHeader("Authorization", "Bearer " + token);
		api = client.build();
	}

	@Override
	public String id() { return "hf-ltx"; }

	@Override
	public boolean available() { return true; }

	@Override
	public int minimumSeconds() { return 1; }

	@Override
	public int maximumSeconds() { return 8; }

	@Override
	public int maximumReferences() { return 1; }

	@Override
	public String submitSegment(UUID flow, Studio.Segment segment, List<Studio.Cut> cuts) {
		int index = segment.shots().getFirst().cutIndex();
		var cut = cuts.get(index);
		try {
			var function = queueFunction();
			var body = new LinkedMultiValueMap<String, Object>();
			body.add("files", new FileSystemResource(files.photo(flow, cut.photo())));
			var upload = api.post().uri("/gradio_api/upload").contentType(MediaType.MULTIPART_FORM_DATA)
					.body(body).retrieve().body(JsonNode.class);
			if (upload == null || !upload.path(0).isString()) throw new Rejected();
			var image = Map.of("path", upload.path(0).asString(), "meta", Map.of("_type", "gradio.FileData"));
			var reference = cut.photo().origin() == Studio.PhotoOrigin.AI ? " Preserve the supplied illustration and composition."
					: " Preserve the actual landmark and composition.";
			var data = Arrays.asList(cut.scene() + "\n" + cut.motion() + reference,
					"distortion, jitter, added objects, added text", image, null, 576, 384,
					"image-to-video", segment.renderSeconds(), 9, 42, false, 1, false);
			var session = UUID.randomUUID().toString().replace("-", "");
			var response = api.post().uri("/gradio_api/queue/join")
					.body(Map.of("data", data, "fn_index", function.index(), "trigger_id", function.trigger(), "session_hash", session))
					.retrieve().body(JsonNode.class);
			var id = response == null ? "" : response.path("event_id").asString("");
			if (!id.matches("[a-f0-9]{32}")) throw new IllegalStateException("Invalid Gradio event ID");
			return session + "." + id;
		} catch (RestClientResponseException ex) {
			int status = ex.getStatusCode().value();
			if (status == 429 || (status == 503
					&& ex.getResponseBodyAsString().toLowerCase(Locale.ROOT).contains("queue is full"))) {
				throw new QueueFull(StudioHttp.retryAfter(ex));
			}
			if (ex.getStatusCode().is4xxClientError()) throw new Rejected();
			throw ex;
		}
	}

	private record QueueFunction(int index, int trigger) {}

	private QueueFunction queueFunction() {
		var config = api.get().uri("/config").retrieve().body(JsonNode.class);
		if (config != null) {
			for (var node : config.path("dependencies")) {
				if (ENDPOINT.equals(node.path("api_name").asString()) && node.path("queue").asBoolean()) {
					int index = node.path("id").asInt(-1);
					int trigger = node.path("targets").path(0).path(0).asInt(-1);
					if (index >= 0 && trigger >= 0) return new QueueFunction(index, trigger);
				}
			}
		}
		throw new Rejected();
	}

	@Override
	public String result(String ticket) {
		if (ticket.matches("[a-f0-9]{32}\\.[a-f0-9]{32}")) {
			return queueResult(ticket.substring(0, 32), ticket.substring(33));
		}
		if (!ticket.matches("[a-f0-9]{32}")) throw new Rejected();
		return api.get().uri(GENERATE + "/{id}", ticket).exchange((request, response) -> {
			if (!response.getStatusCode().is2xxSuccessful()) {
				throw new RestClientResponseException("Could not retrieve Gradio task", response.getStatusCode(),
						response.getStatusText(), response.getHeaders(), null, StandardCharsets.UTF_8);
			}
			try (var stream = new BufferedReader(new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
				String event = "";
				for (String line; (line = stream.readLine()) != null;) {
					if (line.startsWith("event: ")) event = line.substring(7);
					if (line.startsWith("data: ") && event.equals("error")) throw new TaskFailed();
					if (line.startsWith("data: ") && event.equals("complete")) {
						return assetUrl(json.readTree(line.substring(6)));
					}
				}
			}
			return null;
		});
	}

	private String queueResult(String session, String event) {
		return api.get().uri("/gradio_api/queue/data?session_hash={session}", session).exchange((request, response) -> {
			if (!response.getStatusCode().is2xxSuccessful()) {
				throw new RestClientResponseException("Could not retrieve Gradio queue", response.getStatusCode(),
						response.getStatusText(), response.getHeaders(), null, StandardCharsets.UTF_8);
			}
			try (var stream = new BufferedReader(new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
				for (String line; (line = stream.readLine()) != null;) {
					if (!line.startsWith("data: ")) continue;
					var message = json.readTree(line.substring(6));
					if (!event.equals(message.path("event_id").asString())) continue;
					if (message.path("msg").asString().equals("process_completed")) {
						var output = message.path("output");
						if (!message.path("success").asBoolean()) {
							if (output.path("error").asString("").contains("exceeded your ZeroGPU quota")) {
								throw new QuotaExhausted();
							}
							throw new TaskFailed();
						}
						return assetUrl(output.path("data"));
					}
				}
			}
			return null;
		});
	}

	private static String assetUrl(JsonNode result) {
		var item = result.path(0);
		var url = item.path("video").path("url").asString(item.path("url").asString(""));
		if (!PlacePhotos.allowed(url, Set.of(HOST)) || !URI.create(url).getPath().startsWith("/gradio_api/file=")) {
			throw new Rejected();
		}
		return url;
	}
	@Override
	public void download(String locator, Path target) throws IOException {
		var url = URI.create(locator);
		if (!PlacePhotos.allowed(locator, Set.of(HOST)) || !url.getPath().startsWith("/gradio_api/file=")) {
			throw new IOException("Unexpected Hugging Face asset URL");
		}
		StudioFiles.download(api, url, target, StudioFiles.MAX_ASSET_BYTES);
	}
}
