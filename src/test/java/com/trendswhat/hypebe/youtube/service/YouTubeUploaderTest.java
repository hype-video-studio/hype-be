package com.trendswhat.hypebe.youtube.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import com.trendswhat.hypebe.youtube.domain.YouTubeChannel;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Approval;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class YouTubeUploaderTest {
	private static final String SESSION = "https://www.googleapis.com/upload/youtube/v3/videos?upload_id=one";
	private final RestClient.Builder builder = RestClient.builder();
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final YouTubeUploader uploader = new YouTubeUploader(builder.build(), JsonMapper.builder().build());
	private final YouTubeChannel channel = new YouTubeChannel("Channel", "token", Instant.now().plusSeconds(3600));
	private final Approval approval = new Approval(UUID.randomUUID(), true, "Title", "Desc", "private", false, true);
	@TempDir Path dir;

	private Path video() throws IOException {
		return Files.write(dir.resolve("clip.mp4"), new byte[]{1, 2, 3, 4});
	}

	private void interrupted() {
		server.expect(method(HttpMethod.POST)).andExpect(header("X-Upload-Content-Length", "4"))
				.andRespond(withSuccess().header("Location", SESSION));
		server.expect(requestTo(SESSION)).andExpect(method(HttpMethod.PUT))
				.andRespond(withException(new IOException("interrupted")));
	}

	@Test void recoversLostSuccessWithoutCreatingAnotherVideo() throws IOException {
		interrupted();
		server.expect(requestTo(SESSION)).andExpect(header("Content-Range", "bytes */4"))
				.andExpect(header("Content-Length", "0"))
				.andRespond(withSuccess("{\"id\":\"done\"}", MediaType.APPLICATION_JSON));
		assertEquals("done", uploader.upload(channel, approval, video()).videoId());
		server.verify();
	}

	@Test void resumesOnlyMissingBytesOnSameSession() throws IOException {
		interrupted();
		server.expect(requestTo(SESSION)).andExpect(header("Content-Range", "bytes */4"))
				.andRespond(withStatus(HttpStatus.PERMANENT_REDIRECT).header("Range", "bytes=0-1"));
		server.expect(requestTo(SESSION)).andExpect(header("Content-Range", "bytes 2-3/4"))
				.andExpect(content().bytes(new byte[]{3, 4}))
				.andRespond(withSuccess("{\"id\":\"resumed\"}", MediaType.APPLICATION_JSON));
		assertEquals("resumed", uploader.upload(channel, approval, video()).videoId());
		server.verify();
	}

	@Test void distinguishesQuotaAndRejectsUntrustedSession() {
		server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.FORBIDDEN)
				.body("{\"error\":{\"errors\":[{\"reason\":\"quotaExceeded\"}]}}"));
		server.expect(method(HttpMethod.POST)).andRespond(withSuccess().header("Location", "https://example.org/"));
		for (String code : new String[]{"LIMIT", "SESSION"}) {
			assertEquals(code, assertThrows(YouTubeService.UploadFailure.class,
					() -> uploader.upload(channel, approval, video())).getMessage());
		}
		server.verify();
	}
}
