package com.trendswhat.hypebe.studio;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
	private static final String GENERATE = "/gradio_api/call/image_to_video";
	private final StudioFiles files;
	private final ObjectMapper json;
	private final RestClient api;

	HuggingFaceVideoGenerator(StudioFiles files, ObjectMapper json, @Value("${studio.hugging-face.token}") String token) {
		this.files = files;
		this.json = json;
		var client = StudioHttp.client(Duration.ofMinutes(3)).baseUrl("https://" + HOST);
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
			var body = new LinkedMultiValueMap<String, Object>();
			body.add("files", new FileSystemResource(files.photo(flow, index, cut.photo())));
			var upload = api.post().uri("/gradio_api/upload").contentType(MediaType.MULTIPART_FORM_DATA)
					.body(body).retrieve().body(JsonNode.class);
			if (upload == null || !upload.path(0).isTextual()) throw new Rejected();
			var image = Map.of("path", upload.path(0).asText(), "meta", Map.of("_type", "gradio.FileData"));
			var data = Arrays.asList(cut.scene() + "\n" + cut.motion() + " Preserve the actual landmark and composition.",
					"distortion, jitter, added objects, added text", image, null, 384, 576,
					"image-to-video", segment.renderSeconds(), 9, 42, true, 1, false);
			var response = api.post().uri(GENERATE).body(Map.of("data", data))
					.retrieve().body(JsonNode.class);
			var id = response == null ? "" : response.path("event_id").asText("");
			if (!id.matches("[a-f0-9]{32}")) throw new IllegalStateException("Invalid Gradio event ID");
			return id;
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 429) throw new QueueFull(StudioHttp.retryAfter(ex));
			if (ex.getStatusCode().is4xxClientError()) throw new Rejected();
			throw ex;
		}
	}

	@Override
	public String result(String ticket) {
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
						var item = json.readTree(line.substring(6)).path(0);
						var url = item.path("video").path("url").asText(item.path("url").asText(""));
						if (url.isBlank()) throw new Rejected();
						return url;
					}
				}
			}
			return null;
		});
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
