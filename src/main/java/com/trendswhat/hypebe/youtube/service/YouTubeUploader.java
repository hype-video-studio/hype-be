package com.trendswhat.hypebe.youtube.service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.service.StudioHttp;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Stage;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Approval;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Uploaded;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

@Component
class YouTubeUploader {
	private static final Logger log = LoggerFactory.getLogger(YouTubeUploader.class);
	private static final String INSERT = "https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status";
	private static final Set<String> HOSTS = Set.of("www.googleapis.com", "youtube.googleapis.com", "upload.youtube.com");
	private final RestClient http;
	private final ObjectMapper json;

	@Autowired
	YouTubeUploader(ObjectMapper json) {
		this(StudioHttp.client(Duration.ofMinutes(3)).build(), json);
	}

	YouTubeUploader(RestClient http, ObjectMapper json) {
		this.http = http;
		this.json = json;
	}

	Uploaded upload(YouTubeChannel channel, Approval approval, Path video) {
		long size;
		try {
			size = Files.size(video);
		} catch (IOException unavailable) {
			throw DomainException.processingFailed();
		}
		if (size == 0) throw DomainException.processingFailed();
		var session = begin(channel, approval, size);
		try {
			return send(channel, session, video, size, 0);
		} catch (RestClientException failure) {
			if (failure instanceof RestClientResponseException response && response.getStatusCode().is4xxClientError())
				throw rejected("transfer", failure);
			// A lost final response can mean success. Never create another video to recover it.
			channel.update(approval.proposalId(), Stage.CHECKING, null);
			log.warn("YouTube transfer interrupted ({}), checking session", failure.getClass().getSimpleName());
			try {
				var status = http.put().uri(session).headers(h -> h.setBearerAuth(channel.token()))
						.header("Content-Range", "bytes */" + size).contentLength(0)
						.retrieve().toEntity(byte[].class);
				if (status.getStatusCode().value() != 308) return completed(status.getBody());
				var range = status.getHeaders().getFirst("Range");
				if (range == null) return send(channel, session, video, size, 0);
				if (!range.matches("bytes=0-[0-9]{1,18}")) throw new YouTubeService.UploadFailure("UNKNOWN");
				var offset = Long.parseLong(range.substring(8)) + 1;
				if (offset >= size) throw new YouTubeService.UploadFailure("UNKNOWN");
				return send(channel, session, video, size, offset);
			} catch (RestClientException recovery) {
				log.warn("YouTube session check failed ({})", recovery.getClass().getSimpleName());
				throw new YouTubeService.UploadFailure("UNKNOWN");
			}
		}
	}

	private URI begin(YouTubeChannel channel, Approval approval, long size) {
		var metadata = json.writeValueAsBytes(Map.of(
				"snippet", Map.of("title", approval.title(), "description", approval.description(), "categoryId", "22"),
				"status", Map.of("privacyStatus", approval.privacyStatus(), "selfDeclaredMadeForKids", approval.madeForKids(),
						"containsSyntheticMedia", approval.containsSyntheticMedia())));
		try {
			var location = http.post().uri(INSERT).headers(h -> h.setBearerAuth(channel.token()))
					.header("X-Upload-Content-Type", "video/mp4").header("X-Upload-Content-Length", Long.toString(size))
					.contentType(MediaType.APPLICATION_JSON).contentLength(metadata.length).body(metadata)
					.retrieve().toBodilessEntity().getHeaders().getLocation();
			if (location == null || !"https".equals(location.getScheme()) || location.getHost() == null
					|| !HOSTS.contains(location.getHost()) || location.getUserInfo() != null
					|| (location.getPort() != -1 && location.getPort() != 443)) {
				log.warn("YouTube did not return a trusted upload destination");
				throw new YouTubeService.UploadFailure("SESSION");
			}
			return location;
		} catch (RestClientException failure) {
			throw rejected("session", failure);
		}
	}

	private Uploaded send(YouTubeChannel channel, URI session, Path video, long size, long offset) {
		var request = http.put().uri(session).headers(h -> h.setBearerAuth(channel.token()))
				.contentType(MediaType.parseMediaType("video/mp4")).contentLength(size - offset);
		if (offset > 0) request.header("Content-Range", "bytes " + offset + "-" + (size - 1) + "/" + size);
		var result = request.body(out -> {
			try (var input = Files.newInputStream(video)) {
				input.skipNBytes(offset);
				input.transferTo(out);
			}
		}).retrieve().toEntity(byte[].class);
		if (result.getStatusCode().value() == 308) throw new RestClientException("Incomplete upload");
		return completed(result.getBody());
	}

	private Uploaded completed(byte[] body) {
		if (body != null) {
			try {
				var id = json.readTree(body).path("id").asString("");
				if (id.matches("[a-zA-Z0-9_-]{1,64}")) return new Uploaded(id, "https://www.youtube.com/shorts/" + id);
			} catch (tools.jackson.core.JacksonException malformed) {
				throw new RestClientException("Invalid upload response");
			}
		}
		throw new RestClientException("Missing video ID");
	}

	private YouTubeService.UploadFailure rejected(String stage, RestClientException failure) {
		int status = 0;
		String reason = "unspecified";
		if (failure instanceof RestClientResponseException response) {
			status = response.getStatusCode().value();
			try {
				var error = json.readTree(response.getResponseBodyAsByteArray()).path("error");
				var value = error.path("errors").path(0).path("reason").asString("");
				if (value.matches("[a-zA-Z0-9_]{1,64}")) reason = value;
			} catch (tools.jackson.core.JacksonException ignored) {
				// Some gateway errors have no JSON body.
			}
		}
		log.warn("YouTube {} failed: HTTP {}, reason={}, type={}", stage, status, reason, failure.getClass().getSimpleName());
		if (status == 401 || reason.equals("insufficientPermissions")) throw new YouTubeService.Reconnect();
		return new YouTubeService.UploadFailure(switch (reason) {
			case "quotaExceeded", "dailyLimitExceeded", "rateLimitExceeded", "uploadLimitExceeded" -> "LIMIT";
			case "invalidTitle", "invalidDescription", "invalidVideoMetadata", "invalidCategoryId" -> "METADATA";
			default -> status == 403 ? "FORBIDDEN" : stage.equals("session") ? "SESSION" : "REJECTED";
		});
	}
}
