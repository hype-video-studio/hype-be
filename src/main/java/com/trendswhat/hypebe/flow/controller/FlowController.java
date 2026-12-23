package com.trendswhat.hypebe.flow.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.common.web.DomainErrors;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.dto.FlowDtos.CreatedFlow;
import com.trendswhat.hypebe.flow.dto.FlowDtos.DisplayFlow;
import com.trendswhat.hypebe.flow.dto.FlowDtos.MoreIdeas;
import com.trendswhat.hypebe.flow.dto.FlowDtos.Name;
import com.trendswhat.hypebe.flow.dto.FlowDtos.Prompt;
import com.trendswhat.hypebe.flow.dto.FlowDtos.RecentFlows;
import com.trendswhat.hypebe.flow.dto.FlowDtos.Rejection;
import com.trendswhat.hypebe.flow.dto.FlowDtos.Revision;
import com.trendswhat.hypebe.flow.dto.FlowDtos.TurnRequest;
import com.trendswhat.hypebe.flow.service.FlowIdeaService;
import com.trendswhat.hypebe.flow.service.FlowService;
import com.trendswhat.hypebe.flow.service.PlanningProgress;
import jakarta.validation.Valid;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class FlowController {
	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FlowController.class);

	private final FlowService flows;
	private final AuthService auth;
	private final FlowIdeaService ideas;

	FlowController(FlowService flows, AuthService auth, FlowIdeaService ideas) {
		this.flows = flows;
		this.auth = auth;
		this.ideas = ideas;
	}

	@GetMapping("/api/flows")
	ResponseEntity<RecentFlows> recent(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean trash,
			@RequestParam(defaultValue = "") String q, Principal user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(flows.recent(auth.userId(user), page, trash, q));
	}

	@PostMapping(value = "/api/flows", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	CreatedFlow create(@Valid @RequestBody Prompt input, Principal user) {
		return new CreatedFlow(flows.create(auth.userId(user), input.prompt(), input.requestId()));
	}

	@GetMapping("/api/flows/{id}")
	DisplayFlow get(@PathVariable UUID id, Principal user) {
		var flow = flows.get(id, auth.userId(user));
		Rejection notice = null;
		if (flow.ideas() != null) {
			try {
				ideas.checkSavedTopic(flow.prompt());
			} catch (TravelDestination.Required error) {
				notice = DestinationErrors.rejection(error);
			}
		}
		return new DisplayFlow(flow.prompt(), flow.ideas(), notice, flow.thread());
	}

	@PostMapping(value = "/api/flows/{id}/ideas", params = {"!more", "!stream"}, consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<FlowIdeas> ideas(@PathVariable UUID id, Principal user) {
		try {
			return ResponseEntity.ok(ideas.getOrGenerate(id, auth.userId(user)));
		} catch (CannotAcquireLockException busy) {
			return ResponseEntity.accepted().build();
		}
	}

	@PostMapping(value = "/api/flows/{id}/ideas", params = {"stream=true", "!more"},
			consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> stream(@PathVariable UUID id, @Valid @RequestBody TurnRequest request, Principal user) {
		long owner = auth.userId(user);
		var emitter = new SseEmitter(200_000L);
		Thread.startVirtualThread(() -> {
			try {
				var progress = new PlanningProgress(step -> send(emitter, "step", step));
				var thread = ideas.plan(id, owner, request.previous(), request.message().strip(), request.count(), progress);
				if (thread.pending() != null) {
					try {
						thread = ideas.completePitches(id, owner, thread, progress);
					} catch (CannotAcquireLockException | DomainException e) {
						throw e;
					} catch (RuntimeException e) {
						// The first transaction has committed. Return its retryable checkpoint.
						log.warn("Pitch generation failed for flow {}: {}", id, e.getClass().getName());
					}
				}
				send(emitter, "result", thread);
			} catch (TravelDestination.Required error) {
				send(emitter, "notice", DestinationErrors.rejection(error));
			} catch (CannotAcquireLockException busy) {
				send(emitter, "failure", 202);
			} catch (DomainException error) {
				send(emitter, "failure", DomainErrors.status(error).value());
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

	@PostMapping(value = "/api/flows/{id}/ideas", params = "more=true", consumes = MediaType.APPLICATION_JSON_VALUE)
	FlowIdeas more(@PathVariable UUID id, @Valid @RequestBody MoreIdeas request, Principal user) {
		try {
			return ideas.addRecommendation(id, auth.userId(user), request.knownCount(), request.previous());
		} catch (CannotAcquireLockException busy) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}

	@PutMapping(value = "/api/flows/{id}/name", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void rename(@PathVariable UUID id, @Valid @RequestBody Name request, Principal user) {
		flows.rename(id, auth.userId(user), request.name());
	}

	@PutMapping(value = "/api/flows/{id}/prompt", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revise(@PathVariable UUID id, @Valid @RequestBody Revision request, Principal user) {
		flows.revise(id, auth.userId(user), request.prompt(), request.previous());
	}

	@PutMapping(value = "/api/flows/{id}/restore", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void restore(@PathVariable UUID id, Principal user) {
		flows.restore(id, auth.userId(user));
	}
}
