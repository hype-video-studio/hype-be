package com.trendswhat.hypebe.studio;

import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import com.trendswhat.hypebe.flow.service.OpenAiTravelChat;
import com.trendswhat.hypebe.flow.service.TravelBrief;
import com.trendswhat.hypebe.flow.service.TravelDestinations;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@Component
class OpenAiReferenceImageGenerator implements ReferenceImageGenerator {
	private static final String MODEL = "gpt-image-2.6-flare";
	private final RestClient api;
	private final boolean available;
	private final TravelDestinations destinations;

	@Autowired
	OpenAiReferenceImageGenerator(@Value("${spring.ai.openai.api-key}") String key,
			@Value("${spring.ai.openai.base-url}") String baseUrl, TravelDestinations destinations,
			@Value("${studio.local-photos.enabled:false}") boolean local,
			@Value("${studio.local-photos.openai-key:disabled}") String imageKey) {
		this(local ? imageKey : key, local ? "https://api.openai.com/v1" : baseUrl, destinations);
	}

	OpenAiReferenceImageGenerator(String key, String baseUrl, TravelDestinations destinations) {
		this.destinations = destinations;
		available = !key.isBlank() && !key.equals("disabled") && OpenAiTravelChat.isOfficialEndpoint(baseUrl);
		api = StudioHttp.client(Duration.ofMinutes(2)).baseUrl(baseUrl)
				.defaultHeader("Authorization", "Bearer " + key).build();
	}

	@Override
	public String id() { return MODEL; }

	@Override
	public boolean available() { return available; }

	@Override
	public byte[] generate(Studio.Cut cut) {
		if (!available) throw new IllegalStateException("OpenAI image generation is unavailable");
		var response = api.post().uri("/images/generations").body(request(cut)).retrieve().body(JsonNode.class);
		var encoded = response == null ? "" : response.path("data").path(0).path("b64_json").asText("");
		if (encoded.isEmpty() || encoded.length() > StudioFiles.MAX_PHOTO_BYTES * 4 / 3 + 4) {
			throw new IllegalStateException("OpenAI returned no usable reference image");
		}
		return Base64.getDecoder().decode(encoded);
	}

	Map<String, Object> request(Studio.Cut cut) {
		var place = destinations.place(cut.place());
		var framing = TravelBrief.cues(cut.scene() + " " + cut.motion());
		var prompt = """
				Create a photorealistic vertical editorial travel photograph of this destination in South Korea.
				Preserve the recognizable architecture, geography and local details of the named place.
				Natural light, believable scale and perspective, authentic textures, clear focal point.
				No graphic design, illustration, labels, logos, text overlays, watermarks or borders.
				Place: %s
				Framing and lighting cues: %s
				""".formatted(place, framing);
		return Map.of("model", MODEL, "prompt", prompt, "n", 1, "size", "1024x1536",
				"quality", "low", "complexity", "low", "output_format", "jpeg", "output_compression", 85);
	}
}
