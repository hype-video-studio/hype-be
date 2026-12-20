package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** One local inference at a time. The preview is never a project asset until added via audio-edit/media. */
@RestController
@RequestMapping("/api/flows/{id}/studio/audio-edit/generate")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalMusicController {
	private static final int MINIMUM_MIB = 2304;
	private final Users users;
	private final StudioRepository projects;
	private final TravelDestinations destinations;
	private final LocalMusic model;
	private Preview latest;

	LocalMusicController(Users users, StudioRepository projects, TravelDestinations destinations, LocalMusic model) {
		this.users = users;
		this.projects = projects;
		this.destinations = destinations;
		this.model = model;
	}

	record Request(@NotBlank @Size(max = 24) String style, @NotNull Boolean percussion) {}
	record Status(UUID id, String style, boolean percussion, String state, long seconds) {}
	record Menu(boolean installed, int availableMiB, int requiredMiB, Status latest, String csrf) {}

	private static final class Preview {
		final UUID id = UUID.randomUUID();
		final UUID project;
		final long owner;
		final Request request;
		final long start = System.nanoTime();
		final Thread thread;
		volatile byte[] audio;
		volatile long end;
		volatile String state = "RUNNING";

		Preview(UUID project, long owner, Request request, LocalMusic model) {
			this.project = project;
			this.owner = owner;
			this.request = request;
			this.thread = Thread.ofVirtual().name("local-music").unstarted(() -> {
				try {
					audio = model.compose(request.style(), request.percussion());
				} catch (InterruptedException stopped) {
					Thread.currentThread().interrupt();
				} catch (IOException | RuntimeException failed) {
					// A failed composition never substitutes a browser preset or a stock recording.
				} finally {
					end = System.nanoTime();
					state = Thread.currentThread().isInterrupted() ? "CANCELLED" : audio == null ? "FAILED" : "READY";
				}
			});
		}

		Status status() {
			var current = state;
			long now = current.equals("RUNNING") ? System.nanoTime() : end;
			return new Status(id, request.style(), request.percussion(), current, TimeUnit.NANOSECONDS.toSeconds(now - start));
		}
	}

	private Studio.Job project(UUID id, long owner) {
		var job = projects.find(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (job.script() == null || job.selection() == null || !(job.status() == Studio.Status.COMPLETE || job.scriptEditable()))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		return job;
	}

	private synchronized Preview find(UUID id, long owner) {
		return latest != null && latest.owner == owner && latest.project.equals(id) ? latest : null;
	}

	@GetMapping
	ResponseEntity<Menu> inspect(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, CsrfToken csrf) {
		long owner = users.idForSubject(user.getSubject());
		project(id, owner);
		var preview = find(id, owner);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Menu(model.installed(),
				model.availableMiB(), MINIMUM_MIB, preview == null ? null : preview.status(), csrf.getToken()));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Status> compose(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @Valid @RequestBody Request request) {
		long owner = users.idForSubject(user.getSubject());
		var job = project(id, owner);
		if (!LocalMusic.supports(request.style())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		// Imported media and the sample have no idea route. No client text is ever passed to the model.
		if (!job.selection().itinerary().isEmpty()) destinations.require(job.prompt());
		synchronized (this) {
			if (latest != null && latest.thread.isAlive()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
			if (!model.installed()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			var memory = model.availableMiB();
			if (memory >= 0 && memory < MINIMUM_MIB) throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE);
			latest = new Preview(id, owner, request, model);
			latest.thread.start();
			return ResponseEntity.accepted().body(latest.status());
		}
	}

	private Preview owned(UUID id, UUID ticket, OidcUser user) {
		long owner = users.idForSubject(user.getSubject());
		project(id, owner);
		var preview = find(id, owner);
		if (preview == null || !preview.id.equals(ticket)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return preview;
	}

	@GetMapping(value = "/{ticket}", produces = "audio/mpeg")
	ResponseEntity<byte[]> preview(@PathVariable UUID id, @PathVariable UUID ticket, @AuthenticationPrincipal OidcUser user) {
		var preview = owned(id, ticket, user);
		if (!preview.state.equals("READY")) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("audio/mpeg"))
				.body(preview.audio);
	}

	@PostMapping(value = "/{ticket}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
	void cancel(@PathVariable UUID id, @PathVariable UUID ticket, @AuthenticationPrincipal OidcUser user) {
		owned(id, ticket, user).thread.interrupt();
	}

	@PreDestroy
	synchronized void stop() {
		if (latest != null) latest.thread.interrupt();
	}
}
