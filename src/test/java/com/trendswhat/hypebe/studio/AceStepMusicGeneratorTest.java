package com.trendswhat.hypebe.studio;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AceStepMusicGeneratorTest {
	@Test
	void checksReadinessBeforeStartingAnExternalJob() throws Exception {
		var health = new AtomicInteger(503);
		var submissions = new AtomicInteger();
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/health", request -> {
			try (request) {
				request.sendResponseHeaders(health.get(), -1);
			}
		});
		server.createContext("/release_task", request -> {
			try (request) {
				submissions.incrementAndGet();
				var body = """
						{"code":200,"data":{"task_id":"c745c2a0-023e-4ed1-aaa1-a34f492c6c54"}}
						""".getBytes(StandardCharsets.UTF_8);
				request.getResponseHeaders().set("Content-Type", "application/json");
				request.sendResponseHeaders(200, body.length);
				request.getResponseBody().write(body);
			}
		});
		server.start();
		try {
			var adapter = new AceStepMusicGenerator(new ObjectMapper(),
					"http://127.0.0.1:" + server.getAddress().getPort(), "");
			var script = new Studio.Script("풍경", "Soft music", List.of());
			assertThrows(MediaGenerator.Rejected.class, () -> adapter.submit(script, Studio.AudioMode.VOCAL));
			assertEquals(0, submissions.get());

			health.set(429);
			assertThrows(MediaGenerator.QueueFull.class, () -> adapter.submit(script, Studio.AudioMode.VOCAL));
			assertEquals(0, submissions.get());

			health.set(200);
			assertEquals("c745c2a0-023e-4ed1-aaa1-a34f492c6c54", adapter.submit(script, Studio.AudioMode.VOCAL));
			assertEquals(1, submissions.get());
		} finally {
			server.stop(0);
		}
	}
}
