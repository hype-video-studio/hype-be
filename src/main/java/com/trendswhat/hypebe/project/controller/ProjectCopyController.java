package com.trendswhat.hypebe.project.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.project.dto.ProjectCopyDtos.Copy;
import com.trendswhat.hypebe.project.dto.ProjectCopyDtos.Name;
import com.trendswhat.hypebe.project.service.ProjectService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProjectCopyController {
	private final AuthService auth;
	private final ProjectService projects;

	ProjectCopyController(AuthService auth, ProjectService projects) {
		this.auth = auth;
		this.projects = projects;
	}

	@PostMapping(value = "/api/flows/{id}/copies", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	Copy create(@PathVariable UUID id, Principal user, @Valid @RequestBody Name body) {
		return new Copy(projects.copy(id, auth.userId(user), body));
	}
}
