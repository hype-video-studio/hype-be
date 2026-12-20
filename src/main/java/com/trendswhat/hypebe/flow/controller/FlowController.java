package com.trendswhat.hypebe.flow.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PutMapping;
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

	record Prompt(@NotBlank @Size(max=2000) String prompt) {}
	record Name(@NotBlank @Size(max=100) String name) {}
	record Revision(@NotBlank @Size(max=2000) String prompt, @NotBlank @Size(max=2000) String previous) {}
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
	ResponseEntity<RecentFlows> recent(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean trash,
			@RequestParam(defaultValue = "") String q, @AuthenticationPrincipal OidcUser user) {
		if (page < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var offset = (page - 1L) * RECENT_PAGE_SIZE;
		if (q.length() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		long owner = users.idForSubject(user.getSubject());
		var items = !trash && q.isBlank() ? flows.findRecentByOwner(owner, RECENT_PAGE_SIZE + 1, offset)
				: flows.projects(owner, RECENT_PAGE_SIZE + 1, offset, trash, q.strip());
		boolean hasMore = items.size() > RECENT_PAGE_SIZE;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new RecentFlows(List.copyOf(items.subList(0, Math.min(items.size(), RECENT_PAGE_SIZE))), hasMore));
	}

	@PostMapping(value = "/api/flows", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	CreatedFlow create(@Valid @RequestBody Prompt input, @AuthenticationPrincipal OidcUser user) {
		if (input.prompt() == null || input.prompt().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		ideas.requireDestination(input.prompt().strip());
		var id = UUID.randomUUID();
		flows.insert(id, input.prompt().strip(), users.idForSubject(user.getSubject()));
		return new CreatedFlow(id);
	}

	record DisplayFlow(String prompt, List<FlowIdeas.Idea> ideas,
			@JsonInclude(JsonInclude.Include.NON_NULL) DestinationErrors.Rejection topicIssue) {}

	@GetMapping("/api/flows/{id}")
	DisplayFlow get(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		var flow = flows.findByIdAndOwner(id, users.idForSubject(user.getSubject()))
				.map(ideas::forDisplay)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		DestinationErrors.Rejection notice = null;
		if (flow.ideas() != null) {
			try {
				ideas.checkSavedTopic(flow.prompt());
			} catch (TravelDestinations.Required error) {
				notice = DestinationErrors.rejection(error);
			}
		}
		return new DisplayFlow(flow.prompt(), flow.ideas(), notice);
	}

	@PostMapping(value = "/api/flows/{id}/ideas", params = "!more", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<FlowIdeas> ideas(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		try {
			return ResponseEntity.ok(ideas.getOrGenerate(id, users.idForSubject(user.getSubject())));
		} catch (CannotAcquireLockException busy) {
			return ResponseEntity.accepted().build();
		}
	}

	record MoreIdeas(@Min(3) int knownCount, @NotBlank @Size(max = 2000) String previous) {}

	@PostMapping(value = "/api/flows/{id}/ideas", params = "more=true", consumes = MediaType.APPLICATION_JSON_VALUE)
	FlowIdeas more(@PathVariable UUID id, @Valid @RequestBody MoreIdeas request, @AuthenticationPrincipal OidcUser user) {
		try {
			return ideas.addRecommendation(id, users.idForSubject(user.getSubject()), request.knownCount(), request.previous());
		} catch (CannotAcquireLockException busy) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}

	@PutMapping(value = "/api/flows/{id}/name", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void rename(@PathVariable UUID id, @Valid @RequestBody Name request, @AuthenticationPrincipal OidcUser user) {
		if (!flows.rename(id, users.idForSubject(user.getSubject()), request.name().strip())) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}

	@PutMapping(value = "/api/flows/{id}/prompt", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revise(@PathVariable UUID id, @Valid @RequestBody Revision request, @AuthenticationPrincipal OidcUser user) {
		ideas.requireDestination(request.prompt().strip());
		if (!flows.revise(id, users.idForSubject(user.getSubject()), request.prompt().strip(), request.previous())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}

	@PutMapping(value = "/api/flows/{id}/restore", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void restore(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		if (!flows.restore(id, users.idForSubject(user.getSubject()))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
	}

	@DeleteMapping("/api/flows/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		if (!flows.deleteByOwner(id, users.idForSubject(user.getSubject()))) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}
}
