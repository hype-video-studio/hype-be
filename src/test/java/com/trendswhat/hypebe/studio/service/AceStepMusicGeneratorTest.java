package com.trendswhat.hypebe.studio.service;

import java.util.List;

import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class AceStepMusicGeneratorTest {
	@Test
	void checksReadinessBeforeStartingAnExternalJob() {
		var base = "https://music.example.invalid/";
		var builder = RestClient.builder();
		var server = MockRestServiceServer.bindTo(builder).build();
		var adapter = new AceStepMusicGenerator(new ObjectMapper(), base, "");
		ReflectionTestUtils.setField(adapter, "api", builder.build());
		server.expect(requestTo(base + "health")).andExpect(method(HttpMethod.GET))
				.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		server.expect(requestTo(base + "health")).andExpect(method(HttpMethod.GET))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		server.expect(requestTo(base + "health")).andExpect(method(HttpMethod.GET)).andRespond(withSuccess());
		server.expect(requestTo(base + "release_task")).andExpect(method(HttpMethod.POST)).andRespond(withSuccess("""
				{"code":200,"data":{"task_id":"c745c2a0-023e-4ed1-aaa1-a34f492c6c54"}}
				""", MediaType.APPLICATION_JSON));

		var script = new Studio.Script("풍경", "Soft music", List.of());
		assertThrows(MediaGenerator.Rejected.class, () -> adapter.submit(script, Studio.AudioMode.VOCAL));
		assertThrows(MediaGenerator.QueueFull.class, () -> adapter.submit(script, Studio.AudioMode.VOCAL));
		assertEquals("c745c2a0-023e-4ed1-aaa1-a34f492c6c54", adapter.submit(script, Studio.AudioMode.VOCAL));
		server.verify();
	}
}
