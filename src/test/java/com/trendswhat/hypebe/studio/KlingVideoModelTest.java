package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static com.trendswhat.hypebe.studio.KlingVideoModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class KlingVideoModelTest {
	private static final String QUEUE = "https://queue.fal.run/fal-ai/kling-video/";
	private static final String TICKET = "receipt-number";
	private static final String READ = QUEUE + "requests/" + TICKET;
	private final Key key = new Key("local-only-fake-key");
	private final Request request = new Request(new Instructions("camera", new byte[] {1, 2, 3}),
			new Options(ExternalVideoPlan.Tier.PRO, 5), key);
	private MockRestServiceServer queue;
	private MockRestServiceServer files;
	private KlingVideoModel model;

	@BeforeEach
	void offline() {
		var q = RestClient.builder();
		var f = RestClient.builder();
		queue = MockRestServiceServer.bindTo(q).build();
		files = MockRestServiceServer.bindTo(f).build();
		model = new KlingVideoModel(q.build(), f.build());
	}

	@Test void postsOnlyTheApprovedImageAndPromptWithAudioAndRetriesDisabled() {
		queue.expect(requestTo(QUEUE + "v3/pro/image-to-video"))
				.andExpect(method(HttpMethod.POST)).andExpect(header("Authorization", "Key local-only-fake-key"))
				.andExpect(header("X-Fal-No-Retry", "1")).andExpect(header("X-Fal-Store-IO", "0"))
				.andExpect(content().json("""
						{"prompt":"camera","duration":"5","generate_audio":false,"start_image_url":"data:image/jpeg;base64,AQID"}
						""", org.springframework.test.json.JsonCompareMode.STRICT))
				.andRespond(withSuccess("""
						{"request_id":"receipt-number","status_url":"https://ignored.invalid/status"}
						""", MediaType.APPLICATION_JSON));
		var result = model.call(request);
		assertEquals(TICKET, result.getResults().getFirst().getOutput());
		assertEquals(5, result.getMetadata().<Integer>get("seconds"));
		assertFalse(key.toString().contains("fake-key"));
		assertFalse(request.toString().contains("fake-key"));
		assertThrows(Unauthorized.class, () -> new Key("x\nillegal-header-value"));
		queue.verify();
		files.verify();
	}

	@Test void readsOnlyTheQueueAndNeverSendsCredentialsToTheDownloadHost(@TempDir Path root) throws Exception {
		String movie = "https://v3b.fal.media/files/movie.mp4?a=b";
		queue.expect(requestTo(READ + "/status")).andExpect(method(HttpMethod.GET))
				.andExpect(header("Authorization", "Key local-only-fake-key"))
				.andRespond(withSuccess("{\"status\":\"COMPLETED\"}", MediaType.APPLICATION_JSON));
		queue.expect(requestTo(READ)).andExpect(header("Authorization", "Key local-only-fake-key"))
				.andRespond(withSuccess("{\"video\":{\"url\":\"" + movie + "\"}}", MediaType.APPLICATION_JSON));
		files.expect(requestTo(movie)).andExpect(headerDoesNotExist("Authorization"))
				.andRespond(withSuccess("clip", MediaType.APPLICATION_OCTET_STREAM));
		var output = root.resolve("clip.mp4");
		model.retrieve(TICKET, key, output);
		assertEquals("clip", Files.readString(output));
		queue.verify();
		files.verify();
	}

	@Test void keepsTheExistingTicketWhileTheProviderIsBusy(@TempDir Path root) {
		queue.expect(requestTo(READ + "/status"))
				.andRespond(withSuccess("{\"status\":\"IN_QUEUE\"}", MediaType.APPLICATION_JSON));
		assertThrows(NotReady.class, () -> model.retrieve(TICKET, key, root.resolve("clip.mp4")));
		assertThrows(Rejected.class, () -> model.retrieve("../../other/task-id", key, root.resolve("x")));
		queue.verify();
		files.verify();
	}

	@Test void serverErrorsAndBrokenReceiptsDoNotTriggerAPostRetry() {
		queue.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		queue.expect(method(HttpMethod.POST)).andRespond(withSuccess("{\"request_id\":\"../path\"}", MediaType.APPLICATION_JSON));
		assertThrows(Uncertain.class, () -> model.call(request));
		assertThrows(Uncertain.class, () -> model.call(request));
		queue.verify();
	}

	@Test void limitsSignedUrlsToKnownProviderPaths() {
		assertTrue(allowed("https://storage.googleapis.com/falserverless/a.mp4?token=1"));
		for (String url : new String[] {"file:///tmp/local", "http://fal.media/x", "https://fal.media.example.org/a",
				"https://fal.media@localhost/x", "https://x.fal.media:8080/video", "https://storage.googleapis.com/private/x",
				"https://storage.googleapis.com/falserverless/%2e%2e/private"}) assertFalse(allowed(url));
	}
}
