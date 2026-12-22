package com.trendswhat.hypebe.generation.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.generation.domain.WanVideo.Selection;
import com.trendswhat.hypebe.generation.domain.WanVideo.Status;
import com.trendswhat.hypebe.generation.dto.WanVideoDtos.Menu;
import com.trendswhat.hypebe.generation.dto.WanVideoDtos.Progress;
import com.trendswhat.hypebe.generation.service.WanVideoJobs;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio/wan")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class WanVideoController {
	private final AuthService auth;
	private final WanVideoJobs jobs;

	WanVideoController(AuthService auth, WanVideoJobs jobs) {
		this.auth = auth;
		this.jobs = jobs;
	}

	@GetMapping
	Menu inspect(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		return jobs.inspect(id, auth.userId(user), csrf.getToken());
	}

	@GetMapping("/status")
	Progress status(@PathVariable UUID id, Principal user) {
		return new Progress(jobs.latest(id, auth.userId(user)));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	Status start(@PathVariable UUID id, Principal user, @RequestBody Selection request) {
		return jobs.start(id, auth.userId(user), request);
	}

	@PostMapping(value = "/{task}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status cancel(@PathVariable UUID id, @PathVariable UUID task, Principal user) {
		return jobs.cancel(id, auth.userId(user), task);
	}
}
