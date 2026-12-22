package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.trendswhat.hypebe.studio.domain.GenerationProvider;
import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.QueueFull;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.Rejected;
import com.trendswhat.hypebe.studio.domain.MediaGenerator.TaskFailed;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

@Component
public class AgnesVideoGenerator implements MediaGenerator, GenerationProvider.ProgressReporting {
	public static final String ID = "agnes-video-2.5-flash";
	private static final String MODEL = ID;
	private static final String TRIAL_TERMS = "https://agnes-ai.com/en/docs/agnes-video-25-flash.md";
	private static final Pattern FREE_TRIAL_PRICE = Pattern.compile("Angel User Trial Price\\s+`\\$0(?:\\.0+)?\\s*/\\s*second`");
	private static final Set<String> ASSET_HOSTS = Set.of("platform-outputs.agnes-ai.space");
	private final RestClient api;
	private final RestClient files = StudioHttp.client(Duration.ofSeconds(45)).build();
	private final boolean available;
	private final boolean configured;
	private final StudioPhotoLinks links;

	AgnesVideoGenerator(StudioPhotoLinks links, @Value("${studio.agnes.key}") String key,
			@Value("${studio.agnes.free-trial-confirmed}") boolean freeTrialConfirmed) {
		this.links = links;
		var keyKind = key.toLowerCase(Locale.ROOT);
		configured = !key.isBlank();
		available = configured && freeTrialConfirmed && !keyKind.startsWith("apk-") && !keyKind.startsWith("cpk-");
		api = StudioHttp.client(Duration.ofSeconds(25)).baseUrl("https://apihub.agnes-ai.com")
				.defaultHeader("Authorization", "Bearer " + key).build();
	}

	@Override
	public String id() { return ID; }

	@Override
	public boolean available() { return available; }

	@Override
	public boolean canRead() { return configured; }

	@Override
	public int minimumSeconds() { return 4; }

	@Override
	public int maximumSeconds() { return 12; }

	@Override
	public int maximumReferences() { return 5; }

	@Override
	public boolean reusesImageReferences() { return true; }

	@Override
	public boolean canUseLocalPhotos() { return links.available(); }

	@Override
	public String submitSegment(UUID flow, Studio.Segment segment, List<Studio.Cut> cuts) {
		if (!available || !freeTrialPublished()) throw new Rejected();
		try {
			var body = requestBody(segment, cuts, photo -> photo.origin() == null ? photo.url() : links.url(flow, photo));
			var response = api.post().uri("/v1/videos").body(body).retrieve().body(JsonNode.class);
			var ticket = response == null ? "" : response.path("video_id").asString("");
			if (!ticket.matches("(?:video|task)_[a-zA-Z0-9_-]{1,160}")) {
				throw new IllegalStateException("Invalid Agnes video ID");
			}
			return ticket;
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 429 || (ex.getStatusCode().value() == 503
					&& ex.getResponseBodyAsString().contains("video_queue_full"))) throw new QueueFull(StudioHttp.retryAfter(ex));
			if (ex.getStatusCode().is4xxClientError()) throw new Rejected();
			throw ex;
		}
	}

	private boolean freeTrialPublished() {
		try {
			var terms = files.get().uri(TRIAL_TERMS).header("Accept", "text/markdown")
					.header("Cache-Control", "no-cache").retrieve().body(String.class);
			return terms != null && terms.contains("During the limited-time free promotion")
					&& FREE_TRIAL_PRICE.matcher(terms).find();
		} catch (RestClientException ex) {
			return false;
		}
	}

	public static Map<String, Object> requestBody(Studio.Segment segment, List<Studio.Cut> cuts) {
		return requestBody(segment, cuts, Studio.Photo::url);
	}

	static Map<String, Object> requestBody(Studio.Segment segment, List<Studio.Cut> cuts,
			Function<Studio.Photo, String> sourceUrl) {
		var pictures = new LinkedHashMap<String, Integer>();
		var urls = new ArrayList<String>();
		var prompt = new StringBuilder("""
				Create a coherent Korean travel film sequence. Preserve the depicted setting and composition
				from its corresponding reference image. Keep cuts chronological and use their full time ranges.
				Match exposure, color and motion direction between adjacent shots. No titles, overlays, voices or invented buildings.
				""");
		for (var shot : segment.shots()) {
			var cut = cuts.get(shot.cutIndex());
			int picture = pictures.computeIfAbsent(cut.photo().url(), ignored -> {
				urls.add(sourceUrl.apply(cut.photo()));
				return urls.size();
			});
			prompt.append("%d–%d seconds, <Picture %d>. Scene: %s%nMotion: %s%n".formatted(
					shot.startSecond(), shot.endSecond(), picture, cut.scene(), cut.motion()));
			if (cut.photo().origin() == Studio.PhotoOrigin.AI) {
				prompt.append("Animate the supplied AI illustration without adding landmarks or details.\n");
			}
			if (cut.continuePrevious() && shot.startSecond() > 0) {
				prompt.append("Carry the preceding shot's movement into this shot.\n");
			}
		}
		return Map.of("model", MODEL, "mode", "reference", "prompt", prompt.toString(),
				"size", "720P", "n", 1, "aspect_ratio", "9:16",
				"seconds", Integer.toString(segment.renderSeconds()), "images", List.copyOf(urls));
	}

	@Override
	public GenerationProvider.Result poll(String ticket) {
		var response = api.get().uri(spec -> spec.path("/agnesapi").queryParam("video_id", ticket)
				.queryParam("model_name", MODEL).build()).retrieve().body(JsonNode.class);
		if (response == null) throw new IllegalStateException("Empty Agnes video response");
		return parseResult(response);
	}

	static GenerationProvider.Result parseResult(JsonNode response) {
		return switch (response.path("status").asString("")) {
			case "queued", "pending", "processing", "in_progress", "running" -> {
				int percent = response.path("progress").asInt(-1);
				yield new GenerationProvider.Result(null, percent >= 0 && percent <= 100 ? percent : null);
			}
			case "completed" -> {
				var url = response.path("url").asString("");
				if (!PlacePhotos.allowed(url, ASSET_HOSTS)) throw new Rejected();
				yield new GenerationProvider.Result(url, 100);
			}
			case "failed", "cancelled" -> throw new TaskFailed();
			default -> throw new IllegalStateException("Unexpected Agnes video status");
		};
	}

	@Override
	public void download(String locator, Path target) throws IOException {
		if (!PlacePhotos.allowed(locator, ASSET_HOSTS)) throw new IOException("Unexpected Agnes asset URL");
		StudioFiles.download(files, URI.create(locator), target, StudioFiles.MAX_ASSET_BYTES);
	}
}
