package com.trendswhat.hypebe.flow.controller;

import java.util.UUID;
import com.trendswhat.hypebe.flow.service.FlowIdeaService;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.CannotAcquireLockException;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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

	private final FlowRepository flows;
	private final Users users;
	private final FlowIdeaService ideas;

	FlowController(FlowRepository flows, Users users, FlowIdeaService ideas) {
		this.flows = flows;
		this.users = users;
		this.ideas = ideas;
	}

	@PostMapping(value = "/api/flows", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	CreatedFlow create(@RequestBody Prompt input, @AuthenticationPrincipal OidcUser user) {
		if (input.prompt() == null || input.prompt().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		var id = UUID.randomUUID();
		flows.insert(id, input.prompt().strip(), users.idForSubject(user.getSubject()));
		return new CreatedFlow(id);
	}

	@GetMapping("/api/flows/{id}")
	FlowRepository.Flow get(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		return flows.findByIdAndOwner(id, users.idForSubject(user.getSubject()))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	@PostMapping(value = "/api/flows/{id}/ideas", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<FlowIdeas> ideas(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		try {
			return ResponseEntity.ok(ideas.getOrGenerate(id, users.idForSubject(user.getSubject())));
		} catch (CannotAcquireLockException busy) {
			return ResponseEntity.accepted().build();
		}
	}
}
