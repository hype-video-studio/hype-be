package com.trendswhat.hypebe.flow.controller;

import java.util.List;
import java.util.UUID;
import com.trendswhat.hypebe.flow.service.FlowIdeaService;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.springframework.dao.CannotAcquireLockException;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.repository.FlowRepository.RecentFlow;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class FlowController {

	private static final int RECENT_PAGE_SIZE = 12;

	record Prompt(String prompt) {}
	record CreatedFlow(UUID id) {}
	record RecentFlows(List<RecentFlow> items, boolean hasMore) {}

	private final FlowRepository flows;
	private final Users users;
	private final FlowIdeaService ideas;

	FlowController(FlowRepository flows, Users users, FlowIdeaService ideas) {
		this.flows = flows;
		this.users = users;
		this.ideas = ideas;
	}

	@GetMapping("/api/flows")
	ResponseEntity<RecentFlows> recent(@RequestParam(defaultValue = "1") int page, @AuthenticationPrincipal OidcUser user) {
		if (page < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var offset = (page - 1L) * RECENT_PAGE_SIZE;
		var items = flows.findRecentByOwner(users.idForSubject(user.getSubject()), RECENT_PAGE_SIZE + 1, offset);
		boolean hasMore = items.size() > RECENT_PAGE_SIZE;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new RecentFlows(List.copyOf(items.subList(0, Math.min(items.size(), RECENT_PAGE_SIZE))), hasMore));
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
				.map(ideas::forDisplay)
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

	@DeleteMapping("/api/flows/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		if (!flows.deleteByOwner(id, users.idForSubject(user.getSubject()))) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}
}
