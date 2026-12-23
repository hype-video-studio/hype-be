package com.trendswhat.hypebe.flow.controller;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.flow.dto.FlowDtos.CreatedFlow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Real commits and separate connections are required to exercise MySQL's unique-key locking.
@EnabledIfEnvironmentVariable(named = "SPRING_DATASOURCE_URL",
		matches = "jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:\\d+)?/hype_flow_test(\\?.*)?")
@SpringBootTest(properties = {
		"GOOGLE_CLIENT_ID=test-client", "GOOGLE_CLIENT_SECRET=test-secret", "studio.worker.enabled=false"
})
@AutoConfigureMockMvc(addFilters = false)
class FlowCreationMySqlTest {
	@Autowired private MockMvc mvc;
	@Autowired private JsonMapper json;
	@Autowired private UserRepository users;
	@Autowired private JdbcTemplate db;

	private final String owner = UUID.randomUUID().toString();
	private final String other = UUID.randomUUID().toString();
	private final UUID requestId = UUID.randomUUID();

	@BeforeEach
	void createOwner() {
		users.recordLogin(owner, owner + "@example.com");
	}

	@AfterEach
	void cleanUp() {
		db.update("DELETE FROM flow WHERE user_id IN (SELECT id FROM users WHERE google_sub IN (?, ?))", owner, other);
		db.update("DELETE FROM users WHERE google_sub IN (?, ?)", owner, other);
	}

	@Test
	void retriesAfterLosingTheCommittedResponse() throws Exception {
		mvc.perform(request(owner, requestId, "  경주 야경  ")).andExpect(status().isCreated());
		// Discard the response. Only the database knows the original project ID.
		var original = onlyProject(owner);
		assertEquals(original, create(owner, requestId));
		assertEquals(original, onlyProject(owner));
	}

	@Test
	void concurrentSubmissionsReturnTheSameProject() throws Exception {
		var start = new CyclicBarrier(2);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			Callable<UUID> submit = () -> {
				start.await(10, TimeUnit.SECONDS);
				return create(owner, requestId);
			};
			var first = executor.submit(submit);
			var second = executor.submit(submit);
			var id = first.get(15, TimeUnit.SECONDS);
			assertEquals(id, second.get(15, TimeUnit.SECONDS));
			assertEquals(id, onlyProject(owner));
		}
	}

	@Test
	void newRequestsCanReuseTheSameTopic() throws Exception {
		assertNotEquals(create(owner, requestId), create(owner, UUID.randomUUID()));
		assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM flow WHERE user_id = ?", Integer.class,
				users.idForSubject(owner)));
	}

	@Test
	void requestIdsAreScopedToTheOwner() throws Exception {
		users.recordLogin(other, other + "@example.com");
		var first = create(owner, requestId);
		var second = create(other, requestId);
		assertNotEquals(first, second);
		assertEquals(first, create(owner, requestId));
		assertEquals(second, create(other, requestId));
		assertEquals(first, onlyProject(owner));
		assertEquals(second, onlyProject(other));
	}

	@Test
	void comparesTheOriginalRequestEvenAfterTheTopicIsEdited() throws Exception {
		var id = create(owner, requestId);
		mvc.perform(request(owner, requestId, "부산 야경")).andExpect(status().isConflict());
		db.update("UPDATE flow SET prompt = '부산 야경' WHERE id = ?", id.toString());
		mvc.perform(request(owner, requestId, "부산 야경")).andExpect(status().isConflict());
		assertEquals(id, create(owner, requestId));
		assertEquals(id, onlyProject(owner));
		assertEquals("부산 야경", db.queryForObject("SELECT prompt FROM flow WHERE id = ?", String.class, id.toString()));
	}

	@Test
	void requestsWithoutAnIdStillCreateIndependentProjects() throws Exception {
		assertNotEquals(create(owner, null), create(owner, null));
		assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM flow WHERE user_id = ?", Integer.class,
				users.idForSubject(owner)));
	}

	private MockHttpServletRequestBuilder request(String subject, UUID key, String prompt) {
		var body = key == null ? Map.of("prompt", prompt) : Map.of("prompt", prompt, "requestId", key);
		return post("/api/flows").principal(() -> subject).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(body));
	}

	private UUID create(String subject, UUID key) throws Exception {
		var response = mvc.perform(request(subject, key, "경주 야경")).andExpect(status().isCreated())
				.andReturn().getResponse();
		return json.readValue(response.getContentAsByteArray(), CreatedFlow.class).id();
	}

	private UUID onlyProject(String subject) {
		return UUID.fromString(db.queryForObject("SELECT id FROM flow WHERE user_id = ?", String.class,
				users.idForSubject(subject)));
	}
}
