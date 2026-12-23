package com.trendswhat.hypebe.generation.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.generation.domain.ExternalVideo.Status;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan;
import com.trendswhat.hypebe.generation.dto.ExternalVideoDtos.MenuView;
import com.trendswhat.hypebe.generation.dto.ExternalVideoDtos.Step;
import com.trendswhat.hypebe.generation.service.ExternalVideoJobs;
import com.trendswhat.hypebe.generation.service.ExternalVideoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** No GET route in this controller contacts any provider. */
@RestController
@RequestMapping("/api/flows/{id}/studio/external")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class ExternalVideoController {
	private final AuthService auth;
	private final ExternalVideoJobs jobs;
	private final ExternalVideoService service;

	ExternalVideoController(AuthService auth, ExternalVideoJobs jobs, ExternalVideoService service) {
		this.auth = auth;
		this.jobs = jobs;
		this.service = service;
	}

	@GetMapping
	MenuView menu(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		var menu = jobs.menu(id, auth.userId(user));
		return new MenuView(menu.quote(), menu.latest(), csrf.getToken());
	}

	@PostMapping(value = "/jobs", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status create(@PathVariable UUID id, Principal user, @RequestBody ExternalVideoPlan.Consent approval) {
		return jobs.create(id, auth.userId(user), approval);
	}

	@PostMapping(value = "/jobs/{jobId}/step", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status advance(@PathVariable UUID id, @PathVariable UUID jobId, Principal user,
			@RequestBody Step step, HttpServletRequest request) {
		long owner = auth.userId(user);
		var job = jobs.approved(id, jobId, owner, step);
		return service.advance(job, owner, request.getHeader("X-Hype-Video-Key"));
	}

	@GetMapping(value = "/jobs/{jobId}/photos/{index}", produces = MediaType.IMAGE_JPEG_VALUE)
	byte[] reference(@PathVariable UUID id, @PathVariable UUID jobId, @PathVariable int index,
			Principal user) {
		return service.reference(jobs.load(id, jobId, auth.userId(user)), index);
	}

	@PostMapping(value = "/jobs/{jobId}/partial", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status partial(@PathVariable UUID id, @PathVariable UUID jobId, Principal user,
			@RequestBody Step step) {
		long owner = auth.userId(user);
		var job = jobs.approved(id, jobId, owner, step);
		return service.keepFinished(job, owner);
	}

	@PostMapping(value = "/jobs/{jobId}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status close(@PathVariable UUID id, @PathVariable UUID jobId, Principal user,
			@RequestBody Step step) {
		long owner = auth.userId(user);
		var job = jobs.approved(id, jobId, owner, step);
		return service.close(job, owner);
	}
}
