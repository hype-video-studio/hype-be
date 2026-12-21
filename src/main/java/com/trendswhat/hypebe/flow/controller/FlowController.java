package com.trendswhat.hypebe.flow.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PutMapping;
import java.security.Principal;
import java.util.List;
import com.trendswhat.hypebe.flow.service.PlanningThread;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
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
	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FlowController.class);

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
			@RequestParam(defaultValue = "") String q, Principal user) {
		if (page < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var offset = (page - 1L) * RECENT_PAGE_SIZE;
		if (q.length() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		long owner = users.idForSubject(user.getName());
		var items = !trash && q.isBlank() ? flows.findRecentByOwner(owner, RECENT_PAGE_SIZE + 1, offset)
				: flows.projects(owner, RECENT_PAGE_SIZE + 1, offset, trash, q.strip());
		boolean hasMore = items.size() > RECENT_PAGE_SIZE;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new RecentFlows(List.copyOf(items.subList(0, Math.min(items.size(), RECENT_PAGE_SIZE))), hasMore));
	}

	@PostMapping(value = "/api/flows", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	CreatedFlow create(@Valid @RequestBody Prompt input, Principal user) {
		if (input.prompt() == null || input.prompt().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		var id = UUID.randomUUID();
		flows.insert(id, input.prompt().strip(), users.idForSubject(user.getName()));
		return new CreatedFlow(id);
	}

	record DisplayFlow(String prompt, List<FlowIdeas.Idea> ideas,
			@JsonInclude(JsonInclude.Include.NON_NULL) DestinationErrors.Rejection topicIssue,
			@JsonInclude(JsonInclude.Include.NON_NULL) PlanningThread thread) {}

	@GetMapping("/api/flows/{id}")
	DisplayFlow get(@PathVariable UUID id, Principal user) {
		var flow = flows.findByIdAndOwner(id, users.idForSubject(user.getName()))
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
		return new DisplayFlow(flow.prompt(), flow.ideas(), notice, flow.thread());
	}

	@PostMapping(value = "/api/flows/{id}/ideas", params = {"!more", "!stream"}, consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<FlowIdeas> ideas(@PathVariable UUID id, Principal user) {
		try {
			return ResponseEntity.ok(ideas.getOrGenerate(id, users.idForSubject(user.getName())));
		} catch (CannotAcquireLockException busy) {
			return ResponseEntity.accepted().build();
		}
	}

	record TurnRequest(@NotBlank @Size(max = 2000) String previous,
			@jakarta.validation.constraints.NotNull @Size(max = 2000) String message, @Min(0) int count) {}

	@PostMapping(value = "/api/flows/{id}/ideas", params = {"stream=true", "!more"},
			consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> stream(@PathVariable UUID id, @Valid @RequestBody TurnRequest request, Principal user) {
		long owner = users.idForSubject(user.getName());
		var emitter = new SseEmitter(200_000L);
		Thread.startVirtualThread(() -> {
			try {
				var progress = new PlanningThread.Progress(step -> send(emitter, "step", step));
				var thread = ideas.plan(id, owner, request.previous(), request.message().strip(), request.count(), progress);
				if (thread.pending() != null) {
					try {
						thread = ideas.completePitches(id, owner, thread, progress);
					} catch (CannotAcquireLockException | ResponseStatusException e) {
						throw e;
					} catch (RuntimeException e) {
						// The first transaction has committed. Return its retryable checkpoint.
						log.warn("Pitch generation failed for flow {}: {}", id, e.getClass().getName());
					}
				}
				send(emitter, "result", thread);
			} catch (TravelDestinations.Required error) {
				send(emitter, "notice", DestinationErrors.rejection(error));
			} catch (CannotAcquireLockException busy) {
				send(emitter, "failure", 202);
			} catch (ResponseStatusException error) {
				send(emitter, "failure", error.getStatusCode().value());
			} catch (RuntimeException error) {
				send(emitter, "failure", 502);
			} finally {
				emitter.complete();
			}
		});
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no").body(emitter);
	}

	private static void send(SseEmitter emitter, String name, Object data) {
		try {
			emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
		} catch (java.io.IOException | IllegalStateException disconnected) {
			// Finish the paid generation even when the client leaves. Reopening reads the saved turn.
		}
	}

	record MoreIdeas(@Min(1) int knownCount, @NotBlank @Size(max = 2000) String previous) {}

	@PostMapping(value = "/api/flows/{id}/ideas", params = "more=true", consumes = MediaType.APPLICATION_JSON_VALUE)
	FlowIdeas more(@PathVariable UUID id, @Valid @RequestBody MoreIdeas request, Principal user) {
		try {
			return ideas.addRecommendation(id, users.idForSubject(user.getName()), request.knownCount(), request.previous());
		} catch (CannotAcquireLockException busy) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}

	@PutMapping(value = "/api/flows/{id}/name", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void rename(@PathVariable UUID id, @Valid @RequestBody Name request, Principal user) {
		if (!flows.rename(id, users.idForSubject(user.getName()), request.name().strip())) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}

	@PutMapping(value = "/api/flows/{id}/prompt", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revise(@PathVariable UUID id, @Valid @RequestBody Revision request, Principal user) {
		if (!flows.revise(id, users.idForSubject(user.getName()), request.prompt().strip(), request.previous())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}

	@PutMapping(value = "/api/flows/{id}/restore", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void restore(@PathVariable UUID id, Principal user) {
		if (!flows.restore(id, users.idForSubject(user.getName()))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
	}

	@DeleteMapping("/api/flows/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable UUID id, Principal user) {
		if (!flows.deleteByOwner(id, users.idForSubject(user.getName()))) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}
}
