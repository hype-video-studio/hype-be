package com.trendswhat.hypebe.studio;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** A suggestion never writes an edit, saves a project or starts a production job. */
@RestController
@RequestMapping("/api/flows/{id}/studio/edit-assistant")
class EditAssistantController {
	private final Users users;
	private final ProductionRepository productions;
	private final EditAssistant assistant;
	private final EditRequestUsage usage;

	EditAssistantController(Users users, ProductionRepository productions, EditAssistant assistant, EditRequestUsage usage) {
		this.users = users;
		this.productions = productions;
		this.assistant = assistant;
		this.usage = usage;
	}

	record Options(String csrf, boolean available, int remaining) {}
	record Request(@NotNull UUID requestId, Boolean confirmed, @Valid @NotNull EditAssistant.Input input) {}

	@GetMapping
	ResponseEntity<Options> options(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		long owner = ownerOfCompletedProject(id, user);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new Options(csrf.getToken(), assistant.available(), usage.remaining(owner)));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<EditAssistant.Suggestion> suggest(@PathVariable UUID id, Principal user,
			@Valid @RequestBody Request request) {
		long owner = ownerOfCompletedProject(id, user);
		if (!Boolean.TRUE.equals(request.confirmed()) || !request.input().valid())
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		if (!assistant.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		usage.reserve(owner, request.requestId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assistant.suggest(request.input()));
	}

	private long ownerOfCompletedProject(UUID id, Principal user) {
		long owner = users.idForSubject(user.getName());
		var project = productions.find(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (project.phase != Production.Phase.COMPLETE) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return owner;
	}
}
