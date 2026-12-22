package com.trendswhat.hypebe.editor.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.editor.service.EditAssistant;
import com.trendswhat.hypebe.editor.service.EditorAccess;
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
	private final AuthService users;
	private final EditorAccess access;
	private final EditAssistant assistant;

	EditAssistantController(AuthService users, EditorAccess access, EditAssistant assistant) {
		this.users = users;
		this.access = access;
		this.assistant = assistant;
	}

	record Options(String csrf, boolean available, int remaining) {}
	record Request(@NotNull UUID requestId, Boolean confirmed, @Valid @NotNull EditAssistant.Input input) {}

	@GetMapping
	ResponseEntity<Options> options(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		long owner = ownerOfCompletedProject(id, user);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new Options(csrf.getToken(), assistant.available(), access.remaining(owner)));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<EditAssistant.Suggestion> suggest(@PathVariable UUID id, Principal user,
			@Valid @RequestBody Request request) {
		long owner = ownerOfCompletedProject(id, user);
		if (!Boolean.TRUE.equals(request.confirmed()) || !request.input().valid())
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		if (!assistant.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		access.reserve(owner, request.requestId());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assistant.suggest(request.input()));
	}

	private long ownerOfCompletedProject(UUID id, Principal user) {
		long owner = users.userId(user);
		access.requireProduction(id, owner);
		return owner;
	}
}
