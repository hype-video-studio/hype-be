package com.trendswhat.hypebe.studio.service;

import java.net.URI;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@Component
public class LyriaMusic {
	private final RestClient client = StudioHttp.client(Duration.ofSeconds(210)).build();

	public byte[] generate(GeminiOmniVideoModel.Key key, Studio.AudioMode mode, String brief) {
		String prompt = """
				Create original music for a polished broadcast commercial. Make a 45-second recording with
				a complete usable first 30s. Begin immediately, turn at 15s and resolve by 29s. After 30s
				add a separate instrumental tail. Leave space for location sound and spoken dialogue.
				%s
				Creative brief: %s
				""".formatted(mode == Studio.AudioMode.VOCAL ? "Sing original Korean lyrics within the first 29s."
						: "Instrumental only, no voices or vocals.", brief);
		var result = client.post().uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/lyria-4:generateContent"))
				.headers(key::authorize).body(Map.of("contents", List.of(Map.of("parts", List.of(Map.of("text", prompt))))))
				.retrieve().body(JsonNode.class);
		return decode(result);
	}

	public static byte[] decode(JsonNode result) {
		for (var part : result.path("candidates").path(0).path("content").path("parts")) {
			var data = part.path("inlineData");
			if (!data.path("mimeType").asString("").startsWith("audio/")) continue;
			var encoded = data.path("data").asString("");
			if (!encoded.isEmpty() && encoded.length() <= StudioAudio.MAX_UPLOAD_BYTES * 4 / 3 + 4)
				return Base64.getDecoder().decode(encoded);
		}
		throw new IllegalStateException("Missing Lyria audio");
	}
}
