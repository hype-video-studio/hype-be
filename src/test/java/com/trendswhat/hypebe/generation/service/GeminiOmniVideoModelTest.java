package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan.Tier;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Instructions;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Key;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.NotReady;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Options;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Quota;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Rejected;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Request;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Unauthorized;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel.Uncertain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GeminiOmniVideoModelTest {
	private static final String API = "https://generativelanguage.googleapis.com/v1beta/";
	private static final String CREATE = API + "interactions";
	private static final String ID = "video-abc_123";
	private static final String FILE = API + "files/" + ID;
	private static final String DOWNLOAD = FILE + ":download?alt=media";
	private static final String MOCK = "AQ.local-only-fake-key";
	private static final String RESULT = """
			{"status":"completed","steps":[
				{"type":"user_input","content":[{"type":"video","mime_type":"video/mp4","uri":"files/user-input"}]},
				{"type":"model_output","content":[{"type":"text","text":"unused"},
				{"type":"video","mime_type":"video/mp4","uri":"%s"}]}]}
			""";
	private final Key key = new Key(MOCK);
	private final Request request = new Request(new Instructions("camera", new byte[] {1, 2, 3}),
			new Options(Tier.OMNI_1080P, 5), key);
	private MockRestServiceServer interactions;
	private MockRestServiceServer files;
	private GeminiOmniVideoModel model;

	@BeforeEach
	void offline() {
		var q = RestClient.builder();
		var f = RestClient.builder();
		interactions = MockRestServiceServer.bindTo(q).build();
		files = MockRestServiceServer.bindTo(f).build();
		model = new GeminiOmniVideoModel(q.build(), f.build());
	}

	@Test void sendsOnlyTheApprovedImagePromptAndOutputSettings() {
		for (var tier : List.of(Tier.OMNI_1080P, Tier.OMNI_720P)) {
			interactions.expect(requestTo(CREATE))
					.andExpect(method(HttpMethod.POST)).andExpect(header("x-goog-api-key", MOCK))
					.andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
					.andExpect(content().json("""
							{"model":"gemini-omni-1.2-flash","store":true,
							 "input":[{"type":"image","mime_type":"image/jpeg","data":"AQID"},{"type":"text","text":"camera"}],
							 "response_format":{"type":"video","aspect_ratio":"9:16","resolution":"%s","duration":"5s","delivery":"uri"}}
							""".formatted(tier.resolution), org.springframework.test.json.JsonCompareMode.STRICT))
					.andRespond(withSuccess(RESULT.formatted(tier == Tier.OMNI_1080P ? DOWNLOAD : "files/" + ID), MediaType.APPLICATION_JSON));
		}
		for (var tier : List.of(Tier.OMNI_1080P, Tier.OMNI_720P)) {
			var result = model.call(new Request(request.getInstructions(), new Options(tier, 5), key));
			assertEquals(ID, result.getResult().getOutput());
			assertEquals(5, result.getMetadata().<Integer>get("seconds"));
			assertEquals(tier.resolution, result.getMetadata().<String>get("resolution"));
		}
		assertFalse(key.toString().contains(MOCK));
		assertFalse(request.toString().contains(MOCK));
		assertFalse(request.toString().contains("camera"));
		interactions.verify();
		files.verify();
	}

	@Test void backgroundSubmissionPollsOnlyTheSavedInteractionAndReturnsItsFile() {
		interactions.expect(requestTo(CREATE)).andExpect(method(HttpMethod.POST))
				.andExpect(content().json("{\"background\":true,\"store\":true}"))
				.andRespond(withSuccess("{\"id\":\"job-1\",\"status\":\"in_progress\"}", MediaType.APPLICATION_JSON));
		files.expect(requestTo(CREATE + "/job-1")).andExpect(method(HttpMethod.GET))
				.andExpect(header("x-goog-api-key", MOCK))
				.andRespond(withSuccess("{\"id\":\"job-1\",\"status\":\"in_progress\"}", MediaType.APPLICATION_JSON));
		files.expect(requestTo(CREATE + "/job-1")).andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(RESULT.formatted(FILE).replace("{\"status\"", "{\"id\":\"job-1\",\"status\""), MediaType.APPLICATION_JSON));
		var job = model.submit(request);
		assertEquals("job-1", job);
		assertThrows(IllegalArgumentException.class, () -> model.poll("../files/other", key));
		assertThrows(NotReady.class, () -> model.poll(job, key));
		assertEquals(ID, model.poll(job, key));
		interactions.verify();
		files.verify();
	}

	@Test void rejectsInvalidKeysInputsAndOldTiersBeforeNetworkAccess() {
		for (String input : List.of("", "short", "a:b:previous-token", "previous.key.type", "AQ.invalid.space", "x\ninvalid-header", "a".repeat(351)))
			assertThrows(Unauthorized.class, () -> new Key(input));
		for (var option : List.of(new Options(Tier.STANDARD, 5), new Options(Tier.PRO, 5),
				new Options(Tier.OMNI_720P, 2), new Options(Tier.OMNI_1080P, 16)))
			assertThrows(Rejected.class, () -> model.call(new Request(request.getInstructions(), option, key)));
		for (var input : List.of(new Instructions(" ", new byte[] {1}), new Instructions("hi", new byte[0]),
				new Instructions("x".repeat(1501), new byte[] {1}), new Instructions("hi", new byte[2_000_001])))
			assertThrows(Rejected.class, () -> model.call(new Request(input, request.getOptions(), key)));
		interactions.verify();
	}

	@Test void aLostOrMalformedReceiptCannotAuthorizeAnotherPost() {
		var invalid = List.of("{}", "{\"status\":\"in_progress\"}", RESULT.formatted(""),
				RESULT.formatted("https://attacker.invalid/v1beta/files/abc"),
				RESULT.formatted("http://generativelanguage.googleapis.com/v1beta/files/abc"),
				RESULT.formatted(FILE + "?key=anything"), RESULT.formatted(DOWNLOAD + "&url=unexpected"),
				RESULT.formatted(FILE + "/../something"), RESULT.formatted(FILE + "%2fabc"),
				RESULT.formatted("files/" + "a".repeat(101)), RESULT.formatted(FILE).replace("model_output", "user_input"),
				RESULT.formatted(FILE).replace("video/mp4", "text/html"));
		for (var body : invalid) interactions.expect(requestTo(CREATE)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
		interactions.expect(requestTo(CREATE)).andRespond(withServerError());
		interactions.expect(requestTo(CREATE)).andRespond(withException(new IOException("Timeout")));
		for (int i = 0; i < invalid.size() + 2; i++) assertThrows(Uncertain.class, () -> model.call(request));
		interactions.verify();
		files.verify();
	}

	@Test void distinguishesKeyQuotaAndDefiniteRefusals() {
		interactions.expect(requestTo(CREATE)).andRespond(withBadRequest().body("{\"reason\":\"API_KEY_INVALID\"}"));
		interactions.expect(requestTo(CREATE)).andRespond(withStatus(HttpStatus.FORBIDDEN));
		interactions.expect(requestTo(CREATE)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		interactions.expect(requestTo(CREATE)).andRespond(withBadRequest());
		interactions.expect(requestTo(CREATE)).andRespond(withSuccess("{\"status\":\"failed\"}", MediaType.APPLICATION_JSON));
		assertThrows(Unauthorized.class, () -> model.call(request));
		assertThrows(Unauthorized.class, () -> model.call(request));
		assertThrows(Quota.class, () -> model.call(request));
		assertThrows(Rejected.class, () -> model.call(request));
		assertThrows(Rejected.class, () -> model.call(request));
		interactions.verify();
	}

	private void state(String status) {
		files.expect(requestTo(FILE)).andExpect(method(HttpMethod.GET)).andExpect(header("x-goog-api-key", MOCK))
				.andRespond(withSuccess("""
						{"state":"%s","name":"files/%s","mimeType":"video/mp4","downloadUri":"https://untrusted.invalid/out"}
						""".formatted(status, ID), MediaType.APPLICATION_JSON));
	}

	@Test void downloadsOnlyFromTheFixedGoogleFilesEndpointWhenReady(@TempDir Path root) throws Exception {
		var path = root.resolve("clip");
		state("PROCESSING");
		state("ACTIVE");
		files.expect(requestTo(DOWNLOAD)).andExpect(header("x-goog-api-key", MOCK)).andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess("video", MediaType.valueOf("video/mp4")));
		assertThrows(NotReady.class, () -> model.retrieve(ID, key, path));
		assertFalse(Files.exists(path));
		model.retrieve(ID, key, path);
		assertEquals("video", Files.readString(path));
		files.verify();
		interactions.verify();
	}

	@Test void neverForwardsCredentialsOrStoresRedirectsOrOversizedFiles(@TempDir Path root) {
		var path = root.resolve("clip");
		state("ACTIVE");
		files.expect(requestTo(DOWNLOAD)).andRespond(withStatus(HttpStatus.FOUND)
				.header("Location", "https://untrusted.invalid/out"));
		state("ACTIVE");
		files.expect(requestTo(DOWNLOAD)).andRespond(withSuccess("html", MediaType.TEXT_HTML));
		state("ACTIVE");
		files.expect(requestTo(DOWNLOAD)).andRespond(withSuccess("video", MediaType.APPLICATION_OCTET_STREAM)
				.header(HttpHeaders.CONTENT_LENGTH, "100000001"));
		assertThrows(Rejected.class, () -> model.retrieve("../self", key, path));
		assertThrows(RuntimeException.class, () -> model.retrieve(ID, key, path));
		assertThrows(Rejected.class, () -> model.retrieve(ID, key, path));
		assertThrows(Rejected.class, () -> model.retrieve(ID, key, path));
		assertFalse(Files.exists(path));
		files.verify();
		interactions.verify();
	}

	@Test void expiredOrFailedFilesNeverStartANewRender(@TempDir Path root) {
		var path = root.resolve("clip");
		state("FAILED");
		files.expect(requestTo(FILE)).andRespond(withStatus(HttpStatus.NOT_FOUND));
		files.expect(requestTo(FILE)).andRespond(withStatus(HttpStatus.FORBIDDEN));
		files.expect(requestTo(FILE)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		assertThrows(Rejected.class, () -> model.retrieve(ID, key, path));
		assertThrows(Rejected.class, () -> model.retrieve(ID, key, path));
		assertThrows(Unauthorized.class, () -> model.retrieve(ID, key, path));
		assertThrows(Quota.class, () -> model.retrieve(ID, key, path));
		assertFalse(Files.exists(path));
		files.verify();
		interactions.verify();
	}
}
