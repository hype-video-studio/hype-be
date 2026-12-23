package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.trendswhat.hypebe.studio.domain.GenerationProvider;
import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.QueueFull;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.QuotaExhausted;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.Rejected;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.TaskFailed;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class BytePlusVideoGenerator implements MediaGenerator, GenerationProvider.ProgressReporting {
	static final String ID = "byteplus-seedance-1.0-pro";
	private static final String MODEL = "seedance-1-0-pro-250528";
	private static final BigDecimal ONLINE_USD_PER_MILLION_TOKENS = new BigDecimal("2.50");
	private static final long PORTRAIT_720P_TOKENS_PER_SECOND = 704L * 1248 * 24 / 1024;
	private static final String TASKS = "/api/v3/contents/generations/tasks";
	private static final Pattern TASK_ID = Pattern.compile("cgt-[A-Za-z0-9-]{1,96}");
	private static final Set<String> ASSET_HOSTS = Set.of("ark-content-generation-ap-southeast-1.tos-ap-southeast-1.volces.com");
	private static final Set<String> QUOTA_ERRORS = Set.of("SetLimitExceeded", "QuotaExceeded");
	private final RestClient api;
	private final RestClient downloads = StudioHttp.client(Duration.ofSeconds(60)).build();
	private final StudioFiles files;
	private final ObjectMapper json;
	private final boolean configured;
	private final boolean freeOnlyConfirmed;

	@Autowired
	BytePlusVideoGenerator(StudioFiles files, ObjectMapper json, @Value("${studio.byteplus.key}") String key,
			@Value("${studio.byteplus.free-only-confirmed}") boolean freeOnlyConfirmed) {
		this(files, json, StudioHttp.client(Duration.ofSeconds(30)), key, freeOnlyConfirmed);
	}

	BytePlusVideoGenerator(StudioFiles files, ObjectMapper json, RestClient.Builder client, String key, boolean freeOnlyConfirmed) {
		this.files = files;
		this.json = json;
		this.configured = !key.isBlank();
		this.freeOnlyConfirmed = freeOnlyConfirmed;
		client.baseUrl("https://ark.ap-southeast.bytepluses.com");
		if (configured) client.defaultHeaders(headers -> headers.setBearerAuth(key.strip()));
		this.api = client.build();
	}

	@Override public String id() { return ID; }
	@Override public boolean available() { return configured && freeOnlyConfirmed; }
	@Override public boolean canRead() { return configured; }
	@Override public int minimumSeconds() { return 2; }
	@Override public int maximumSeconds() { return 12; }
	@Override public int maximumReferences() { return 1; }
	@Override public boolean reusesImageReferences() { return true; }
	@Override
	public BigDecimal estimateUsd(int renderSeconds) {
		return ONLINE_USD_PER_MILLION_TOKENS.multiply(BigDecimal.valueOf(PORTRAIT_720P_TOKENS_PER_SECOND * renderSeconds))
				.movePointLeft(6);
	}

	@Override
	public String submitSegment(UUID flow, Studio.Segment segment, List<Studio.Cut> cuts) {
		if (!available() || segment.renderSeconds() < minimumSeconds() || segment.renderSeconds() > maximumSeconds()) {
			throw new Rejected();
		}
		var body = requestBody(segment, cuts, photo -> {
			try {
				return files.videoFirstFrame(flow, photo);
			} catch (IOException unreadable) {
				throw new Rejected();
			}
		});
		try {
			var response = api.post().uri(TASKS).contentType(MediaType.APPLICATION_JSON).body(body)
					.retrieve().body(JsonNode.class);
			var ticket = response == null ? "" : response.path("id").asString("");
			if (!TASK_ID.matcher(ticket).matches()) throw new IllegalStateException("Invalid BytePlus task ID");
			return ticket;
		} catch (RestClientResponseException error) {
			var known = knownFailure(error);
			if (known != error) throw known;
			if (error.getStatusCode().is4xxClientError()) throw new Rejected();
			// A server or transport error may have arrived after BytePlus accepted the job.
			// The worker preserves its uncertain submission state instead of creating it again.
			throw error;
		}
	}

	static Map<String, Object> requestBody(Studio.Segment segment, List<Studio.Cut> cuts,
			Function<Studio.Photo, String> firstFrame) {
		if (segment.shots().isEmpty()) throw new Rejected();
		var reference = cuts.get(segment.shots().getFirst().cutIndex()).photo();
		if (reference == null) throw new Rejected();
		var prompt = new StringBuilder("""
				Animate this real Korean travel location into a portrait travel film.
				Preserve the architecture and details of the first frame. Do not invent landmarks, add signage or insert titles.
				Follow these time ranges in order:
				""");
		Studio.Cut previous = null;
		for (var shot : segment.shots()) {
			var cut = cuts.get(shot.cutIndex());
			if (cut.photo() == null || !reference.url().equals(cut.photo().url())) throw new Rejected();
			prompt.append("%d–%d seconds: %s%nCamera motion: %s%n".formatted(
					shot.startSecond(), shot.endSecond(), cut.scene(), cut.motion()));
			if (previous != null && cut.continuesFrom(previous)) {
				prompt.append("Continue the preceding shot's camera movement without a jump cut.\n");
			}
			previous = cut;
		}
		return Map.of("model", MODEL, "resolution", "720p", "ratio", "9:16",
				"duration", segment.renderSeconds(), "watermark", false, "content", List.of(
						Map.of("type", "text", "text", prompt.toString()),
						Map.of("type", "image_url", "role", "first_frame", "image_url", Map.of("url", firstFrame.apply(reference)))));
	}

	@Override
	public GenerationProvider.Result poll(String ticket) {
		if (!canRead() || !TASK_ID.matcher(ticket).matches()) throw new TaskFailed();
		try {
			var response = api.get().uri(TASKS + "/{ticket}", ticket).retrieve().body(JsonNode.class);
			if (response == null) throw new IllegalStateException("Empty BytePlus video response");
			return parseResult(response);
		} catch (RestClientResponseException error) {
			if (error.getStatusCode().value() == 404) throw new TaskFailed();
			throw knownFailure(error);
		}
	}

	static GenerationProvider.Result parseResult(JsonNode response) {
		return switch (response.path("status").asString("")) {
			case "queued", "running" -> new GenerationProvider.Result(null, null);
			case "succeeded" -> {
				var url = response.path("content").path("video_url").asString("");
				if (!PlacePhotos.allowed(url, ASSET_HOSTS)) throw new TaskFailed();
				yield new GenerationProvider.Result(url, 100);
			}
			case "failed", "cancelled", "canceled", "expired" -> {
				if (QUOTA_ERRORS.contains(response.path("error").path("code").asString(""))) throw new QuotaExhausted();
				throw new TaskFailed();
			}
			default -> throw new IllegalStateException("Unexpected BytePlus video status");
		};
	}

	private RuntimeException knownFailure(RestClientResponseException error) {
		if (error.getStatusCode().value() != 429) return error;
		try {
			var response = json.readTree(error.getResponseBodyAsByteArray());
			if (response != null && QUOTA_ERRORS.contains(response.path("error").path("code").asString(""))) {
				return new QuotaExhausted();
			}
		} catch (JacksonException ignored) {
			// A plain HTTP 429 is still a temporary request limit.
		}
		return new QueueFull(StudioHttp.retryAfter(error));
	}

	@Override
	public void download(String locator, Path target) throws IOException {
		if (!PlacePhotos.allowed(locator, ASSET_HOSTS)) throw new IOException("Unexpected BytePlus asset URL");
		StudioFiles.download(downloads, URI.create(locator), target, StudioFiles.MAX_ASSET_BYTES);
	}
}
