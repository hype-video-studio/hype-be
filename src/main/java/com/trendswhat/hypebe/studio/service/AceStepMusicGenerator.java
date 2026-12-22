package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MusicGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class AceStepMusicGenerator implements MusicGenerator {
	private final URI base;
	private final RestClient api;
	private final ObjectMapper json;

	AceStepMusicGenerator(ObjectMapper json,
			@Value("${studio.ace-step.url}") String url, @Value("${studio.ace-step.key}") String key) {
		this.json = json;
		this.base = url.isBlank() ? null : URI.create(url.endsWith("/") ? url : url + "/");
		var request = StudioHttp.client(Duration.ofSeconds(20));
		if (!key.isBlank()) request.defaultHeader("Authorization", "Bearer " + key);
		api = request.build();
	}

	@Override
	public String id() { return "ace-step"; }

	@Override
	public boolean available() { return base != null; }

	@Override
	public String submit(Studio.Script script, Studio.AudioMode mode) {
		// This check takes place before a generation request can reach the renderer.
		try {
			api.get().uri(base.resolve("health")).retrieve().toBodilessEntity();
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 429) throw new MediaGenerator.QueueFull(StudioHttp.retryAfter(ex));
			throw new MediaGenerator.Rejected();
		} catch (RestClientException ex) {
			throw new MediaGenerator.Rejected();
		}
		boolean vocal = mode == Studio.AudioMode.VOCAL;
		var lyricsLines = script.cuts().stream().map(Studio.Cut::lyric)
				.filter(line -> line != null && !line.isBlank()).collect(Collectors.joining("\n"));
		boolean wordless = vocal && lyricsLines.isBlank();
		var lyrics = vocal ? "[Verse]\n" + (wordless ? "아아, 라라라\n음음, 라라라" : lyricsLines) : "[Instrumental]";
		var style = Objects.requireNonNullElse(script.musicStyle(), "Cinematic travel soundtrack");
		var prompt = style + (vocal
				? (wordless ? ". Wordless humming and vocalise, soft open vowels, no spoken words."
					: ". Clear natural Korean singing, begin vocals promptly.")
				: ". Instrumental background music only, no singing, humming or spoken voice.");
		var result = post("release_task", Map.ofEntries(
				Map.entry("prompt", prompt), Map.entry("lyrics", lyrics),
				Map.entry("vocal_language", vocal ? "ko" : "unknown"),
				Map.entry("audio_duration", Studio.TOTAL_SECONDS), Map.entry("audio_format", "mp3"),
				Map.entry("thinking", false), Map.entry("batch_size", 1), Map.entry("inference_steps", 8),
				Map.entry("use_cot_caption", false), Map.entry("use_cot_metas", false), Map.entry("use_cot_language", false)));
		return UUID.fromString(result.path("task_id").asString("")).toString();
	}

	@Override
	public String result(String ticket) {
		var result = post("query_result", Map.of("task_id_list", java.util.List.of(ticket))).path(0);
		return switch (result.path("status").asInt(-1)) {
			case 0 -> null;
			case 1 -> {
				var path = json.readTree(result.path("result").asString("[]")).path(0).path("file").asString("");
				if (!path.startsWith("/v1/audio?")) throw new MediaGenerator.Rejected();
				yield base.resolve("v1/audio?" + path.substring("/v1/audio?".length())).toString();
			}
			case 2 -> throw new MediaGenerator.TaskFailed();
			default -> throw new IllegalStateException("Unexpected ACE-Step status");
		};
	}

	@Override
	public void download(String locator, Path target) throws IOException {
		var url = URI.create(locator);
		var path = locator.split("\\?", 2)[0];
		if (!base.resolve("v1/audio").toString().equals(path)) throw new IOException("Unexpected ACE-Step asset URL");
		StudioFiles.download(api, url, target, StudioFiles.MAX_ASSET_BYTES);
	}

	private JsonNode post(String path, Map<String, ?> payload) {
		try {
			var body = json.writeValueAsBytes(payload);
			var response = api.post().uri(base.resolve(path)).contentType(MediaType.APPLICATION_JSON)
					.contentLength(body.length).body(body).retrieve().body(JsonNode.class);
			if (response == null) throw new IllegalStateException("Empty ACE-Step response");
			if (response.path("code").asInt(500) < 500 && response.path("code").asInt(500) >= 400) {
				throw new MediaGenerator.Rejected();
			}
			if (response.path("code").asInt(500) != 200) throw new IllegalStateException("ACE-Step request failed");
			return response.path("data");
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 429) throw new MediaGenerator.QueueFull(StudioHttp.retryAfter(ex));
			if (path.equals("release_task") && ex.getStatusCode().value() == 503
					&& ex.getResponseBodyAsString().contains("ACE_BRIDGE_NOT_READY")) throw new MediaGenerator.Rejected();
			if (ex.getStatusCode().is4xxClientError()) throw new MediaGenerator.Rejected();
			throw ex;
		}
	}
}
