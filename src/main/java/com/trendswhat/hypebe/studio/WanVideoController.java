package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import static com.trendswhat.hypebe.studio.WanVideoJobs.*;

@RestController
@RequestMapping("/api/flows/{id}/studio/wan")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class WanVideoController {
	private final Users users;
	private final LocalRenditions copies;
	private final WanVideoJobs jobs;
	private final WanVideoModel model;

	WanVideoController(Users users, LocalRenditions copies, WanVideoJobs jobs, WanVideoModel model) {
		this.users = users;
		this.copies = copies;
		this.jobs = jobs;
		this.model = model;
	}

	record Menu(String revision, List<Scene> cuts, WanVideoModel.Machine machine, Status latest, String csrf) {}
	record Progress(Status latest) {}

	@GetMapping
	Menu inspect(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, CsrfToken csrf) {
		var owner = users.idForSubject(user.getSubject());
		var project = copies.eligible(id, owner);
		var cuts = project.script().cuts();
		var scenes = java.util.stream.IntStream.range(0, cuts.size()).mapToObj(i -> {
			var cut = cuts.get(i);
			return new Scene(i, cut.title(), cut.endSecond() - cut.startSecond(),
					!cut.photo().url().startsWith("urn:hype:card:"));
		}).toList();
		return new Menu(project.generationRevision(), scenes, model.inspect(), jobs.latest(id, owner), csrf.getToken());
	}

	@GetMapping("/status")
	Progress status(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		return new Progress(jobs.latest(id, users.idForSubject(user.getSubject())));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	Status start(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @RequestBody Selection request) {
		return jobs.start(id, users.idForSubject(user.getSubject()), request);
	}

	@PostMapping(value = "/{task}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status cancel(@PathVariable UUID id, @PathVariable UUID task, @AuthenticationPrincipal OidcUser user) {
		return jobs.cancel(id, users.idForSubject(user.getSubject()), task);
	}
}
