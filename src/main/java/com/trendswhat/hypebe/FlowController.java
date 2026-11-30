package com.trendswhat.hypebe;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class FlowController {

	record Prompt(String prompt) {}
	record CreatedFlow(UUID id) {}

	private final JdbcClient db;
	private final Users users;

	FlowController(JdbcClient db, Users users) {
		this.db = db;
		this.users = users;
	}

	@PostMapping(value = "/api/flows", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	CreatedFlow create(@RequestBody Prompt input, @AuthenticationPrincipal OidcUser user) {
		if (input.prompt() == null || input.prompt().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		var id = UUID.randomUUID();
		db.sql("INSERT INTO flow (id, prompt, user_id) VALUES (?, ?, ?)")
				.params(id.toString(), input.prompt().strip(), users.profile(user.getSubject()).id()).update();
		return new CreatedFlow(id);
	}

	@GetMapping("/api/flows/{id}")
	Prompt get(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		return db.sql("SELECT prompt FROM flow WHERE id = ? AND user_id = ?")
				.params(id.toString(), users.profile(user.getSubject()).id()).query(String.class).optional()
				.map(Prompt::new)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}
}
