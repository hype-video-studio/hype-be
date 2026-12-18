package com.trendswhat.hypebe.studio;

import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import static com.trendswhat.hypebe.studio.ExternalVideoJobs.*;

/** No GET route in this controller contacts any provider. */
@RestController
@RequestMapping("/api/flows/{id}/studio/external")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class ExternalVideoController {
	private final Users users;
	private final ExternalVideoJobs jobs;
	private final ExternalVideoService service;
	record MenuView(ExternalVideoPlan.Quote quote, Status latest, String csrf) {}
	record Step(long version, String approval, int usdMillis, boolean confirmed) {}

	ExternalVideoController(Users users, ExternalVideoJobs jobs, ExternalVideoService service) {
		this.users = users;
		this.jobs = jobs;
		this.service = service;
	}

	@GetMapping
	MenuView menu(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, CsrfToken csrf) {
		var menu = jobs.menu(id, users.idForSubject(user.getSubject()));
		return new MenuView(menu.quote(), menu.latest(), csrf.getToken());
	}

	@PostMapping(value = "/jobs", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status create(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @RequestBody ExternalVideoPlan.Consent approval) {
		return jobs.create(id, users.idForSubject(user.getSubject()), approval);
	}

	@PostMapping(value = "/jobs/{jobId}/step", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status advance(@PathVariable UUID id, @PathVariable UUID jobId, @AuthenticationPrincipal OidcUser user,
			@RequestBody Step step, HttpServletRequest request) {
		long owner = users.idForSubject(user.getSubject());
		var job = jobs.load(id, jobId, owner);
		job.verify(step.version(), step.approval(), step.usdMillis(), step.confirmed());
		return service.advance(job, owner, request.getHeader("X-Hype-Video-Key"));
	}

	@GetMapping(value = "/jobs/{jobId}/photos/{index}", produces = MediaType.IMAGE_JPEG_VALUE)
	byte[] reference(@PathVariable UUID id, @PathVariable UUID jobId, @PathVariable int index,
			@AuthenticationPrincipal OidcUser user) {
		return service.reference(jobs.load(id, jobId, users.idForSubject(user.getSubject())), index);
	}

	@PostMapping(value = "/jobs/{jobId}/partial", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status partial(@PathVariable UUID id, @PathVariable UUID jobId, @AuthenticationPrincipal OidcUser user,
			@RequestBody Step step) {
		long owner = users.idForSubject(user.getSubject());
		var job = jobs.load(id, jobId, owner);
		job.verify(step.version(), step.approval(), step.usdMillis(), step.confirmed());
		return service.keepFinished(job, owner);
	}

	@PostMapping(value = "/jobs/{jobId}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status close(@PathVariable UUID id, @PathVariable UUID jobId, @AuthenticationPrincipal OidcUser user,
			@RequestBody Step step) {
		long owner = users.idForSubject(user.getSubject());
		var job = jobs.load(id, jobId, owner);
		job.verify(step.version(), step.approval(), step.usdMillis(), step.confirmed());
		return service.close(job, owner);
	}
}
