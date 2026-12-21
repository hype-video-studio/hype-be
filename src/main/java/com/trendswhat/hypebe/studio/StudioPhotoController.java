package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.service.TravelBrief;
import com.trendswhat.hypebe.flow.service.TravelDestinations;

import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.Studio.Status.*;

@RestController
@RequestMapping("/api/flows/{id}/studio")
class StudioPhotoController {
	private final StudioRepository jobs;
	private final Users users;
	private final StudioFiles files;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;
	private final StudioQueries queries;

	StudioPhotoController(StudioRepository jobs, Users users, StudioFiles files,
			StudioReferences references, Optional<LocalStoryboards> local, TravelDestinations destinations,
			StudioQueries queries) {
		this.jobs = jobs;
		this.users = users;
		this.files = files;
		this.references = references;
		this.local = local.orElse(null);
		this.destinations = destinations;
		this.queries = queries;
	}

	record PhotoChoiceRequest(@NotBlank String revision) {}
	record PhotoRetryRequest(@NotBlank String revision, boolean includeCards) {}

	@GetMapping("/photos/{index}")
	ResponseEntity<Resource> photo(@PathVariable UUID id, @PathVariable int index, Principal user) {
		var job = queries.load(id, users.idForSubject(user.getName()));
		if (job.script() == null || index < 0 || index >= job.script().cuts().size()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		var photo = job.script().cuts().get(index).photo();
		if (photo == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var path = files.photo(id, photo);
		if (!Files.isRegularFile(path) && (local != null || !files.savePhoto(id, photo))) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		return StudioResources.file(path, MediaType.IMAGE_JPEG);
	}

	record PhotoMenu(List<StudioReferences.Choice> choices, String csrf, String timeOfDay,
			String alternativeId, boolean generationAvailable) {}

	@GetMapping(value = "/photos/{index}/choices", params = "quick=true")
	ResponseEntity<PhotoMenu> savedPhotoChoices(@PathVariable UUID id, @PathVariable int index,
			Principal user, CsrfToken csrf) {
		var job = editablePhoto(id, user, index);
		var generated = local == null ? null : references.generatedChoice(job, index);
		var choices = photoChoices(job, index, true, generated);
		var light = ShotLight.forCut(job.script().cuts().get(index));
		boolean enabled = local != null && local.lookupEnabled() && job.localPipeline()
				&& references.imageGenerationAvailable();
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PhotoMenu(
				choices, csrf.getToken(), light.label(), generated == null ? null : generated.id(), enabled));
	}

	@GetMapping("/photos/{index}/choices")
	List<StudioReferences.Choice> photoChoices(@PathVariable UUID id, @PathVariable int index,
			Principal user) {
		var job = editablePhoto(id, user, index);
		var generated = local == null ? null : references.generatedChoice(job, index);
		return photoChoices(job, index, false, generated);
	}

	private List<StudioReferences.Choice> photoChoices(Studio.Job job, int index, boolean quick,
			StudioReferences.Choice generated) {
		var cut = job.script().cuts().get(index);
		var light = ShotLight.forCut(cut);
		if (job.general()) return List.of();
		var options = new java.util.LinkedHashMap<String, StudioReferences.Choice>();
		try {
			if (local != null) {
				if (generated != null) options.put(generated.id(), generated);
				for (var item : local.choices(job, index)) {
					if (!item.photo().titleCard()) options.putIfAbsent(item.id(), item.forLight(light));
				}
				if (!local.lookupEnabled()) return List.copyOf(options.values());
				if (!quick) {
					try {
						destinations.require(job.prompt());
						destinations.place(cut.place());
					} catch (TravelDestinations.Required unregistered) {
						return List.copyOf(options.values());
					}
				}
			} else destinations.require(job.prompt());
			// Both GETs are read-only with respect to the project and never submit billable work.
			var candidates = quick ? references.cachedChoices(job, index) : references.choices(job, index);
			for (var item : candidates) {
				if (!item.photo().titleCard()) options.putIfAbsent(item.id(), item.forLight(light));
			}
			return List.copyOf(options.values());
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	private final java.util.Set<String> generatingPhotos = java.util.concurrent.ConcurrentHashMap.newKeySet();

	@PostMapping(value = "/photos/{index}/generate", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioReferences.Choice generatePhoto(@PathVariable UUID id, @PathVariable int index,
			Principal user, @Valid @RequestBody PhotoChoiceRequest request) {
		var job = editablePhoto(id, user, index);
		if (!job.scriptRevision().equals(request.revision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (local == null || !local.lookupEnabled() || !job.localPipeline())
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		var cut = job.script().cuts().get(index);
		// No place, model, prompt, endpoint or arbitrary reference may be specified by the requester.
		destinations.require(job.prompt());
		destinations.place(cut.place());
		if (job.script().cuts().size() > Studio.MAX_CUTS || !TravelBrief.allowed(cut.scene())
				|| !TravelBrief.allowed(cut.motion()) || !TravelBrief.allowed(cut.title()))
			throw new ProviderMedia.Unsupported();
		var active = id + "/" + index;
		if (!generatingPhotos.add(active)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		try {
			var cached = references.generatedChoice(job, index);
			if (cached != null) return cached;
			if (!references.imageGenerationAvailable()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			if (!jobs.reservePhotoChoice(job, users.idForSubject(user.getName())))
				throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
			var result = references.createChoice(job, index);
			if (result == null) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
			var current = editablePhoto(id, user, index);
			if (!request.revision().equals(current.scriptRevision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
			return result;
		} finally {
			generatingPhotos.remove(active);
		}
	}

	@GetMapping("/photos/{index}/choices/{choiceId}")
	ResponseEntity<Resource> photoChoicePreview(@PathVariable UUID id, @PathVariable int index,
			@PathVariable String choiceId, Principal user) {
		var job = editablePhoto(id, user, index);
		var choice = findChoice(job, index, choiceId);
		return StudioResources.file(files.photo(id, choice.photo()), MediaType.IMAGE_JPEG);
	}

	@PutMapping(value = "/photos/{index}/choices/{choiceId}", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View choosePhoto(@PathVariable UUID id, @PathVariable int index, @PathVariable String choiceId,
			Principal user, @Valid @RequestBody PhotoChoiceRequest request) {
		var job = editablePhoto(id, user, index);
		if (!job.scriptRevision().equals(request.revision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if ("previous".equals(choiceId)) {
			var previous = jobs.previousPhoto(job, index)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
			if (previous.titleCard()) throw new ResponseStatusException(HttpStatus.CONFLICT);
			var hash = files.photoFingerprint(id, previous);
			if (hash == null || (previous.contentHash() != null && !hash.equals(previous.contentHash()))) {
				throw new ResponseStatusException(HttpStatus.CONFLICT);
			}
			return replacePhoto(job, users.idForSubject(user.getName()), index, previous.withHash(hash));
		}
		var choice = findChoice(job, index, choiceId);
		if (!choice.photo().contentHash().equals(files.photoFingerprint(id, choice.photo()))) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return replacePhoto(job, users.idForSubject(user.getName()), index, choice.photo().picked());
	}

	@PutMapping(value = "/photos/{index}/upload", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE,
			MediaType.APPLICATION_OCTET_STREAM_VALUE})
	Studio.View uploadPhoto(@PathVariable UUID id, @PathVariable int index, @RequestParam String revision,
			Principal user, HttpServletRequest request) {
		var job = editablePhoto(id, user, index);
		if (!job.scriptRevision().equals(revision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (request.getContentLengthLong() > StudioFiles.MAX_PHOTO_BYTES) {
			throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		}
		Studio.Photo photo;
		try (var input = request.getInputStream()) {
			photo = files.saveLocalPhoto(id, input, Studio.PhotoOrigin.UPLOAD, null);
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		return replacePhoto(job, users.idForSubject(user.getName()), index, photo);
	}

	@PostMapping(value = "/photos/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> retryPhotos(@PathVariable UUID id, Principal user,
			@Valid @RequestBody PhotoRetryRequest request) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		if (job.status() == SCRIPT_PENDING && job.script() != null) {
			return ResponseEntity.accepted().body(queries.view(job));
		}
		if (!job.scriptEditable() || !job.scriptRevision().equals(request.revision()))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		var script = job.script();
		if (request.includeCards() && local != null) {
			// Old projects keep their original cards unless this action was requested on an editable copy.
			script = script.withCuts(script.cuts().stream().map(cut ->
					cut.photo() != null && cut.photo().titleCard() ? cut.withPhoto(null) : cut).toList());
		}
		if (script.cuts().stream().allMatch(cut -> cut.photo() != null)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (local != null) {
			destinations.require(job.prompt());
			var resolved = local.resolve(id, script);
			boolean pending = resolved.cuts().stream().anyMatch(cut -> cut.photo() == null);
			boolean saved = pending ? jobs.updateScriptAndPrepare(job, owner, resolved) : jobs.updateScript(job, owner, resolved);
			if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
			var result = queries.view(id, owner);
			return pending ? ResponseEntity.accepted().body(result) : ResponseEntity.ok(result);
		}
		ProviderMedia.check(destinations, job, job.script());
		if (!jobs.queueReferenceRetry(job, owner)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return ResponseEntity.accepted().body(queries.view(id, owner));
	}

	private static final class DuplicateReference extends RuntimeException {
		final int number;
		DuplicateReference(int number) { this.number = number; }
	}

	@ExceptionHandler(DuplicateReference.class)
	ResponseEntity<Map<String, Integer>> duplicateReference(DuplicateReference error) {
		return ResponseEntity.unprocessableContent().body(Map.of("duplicateCut", error.number));
	}

	private Studio.View replacePhoto(Studio.Job job, long owner, int index, Studio.Photo photo) {
		var cuts = new ArrayList<>(job.script().cuts());
		for (int other = 0; other < cuts.size(); other++) {
			var existing = cuts.get(other).photo();
			if (other != index && existing != null && (photo.url().equals(existing.url())
					|| photo.contentHash().equals(files.photoFingerprint(job.id(), existing)))) {
				throw new DuplicateReference(other + 1);
			}
		}
		cuts.set(index, cuts.get(index).withPhoto(photo));
		var script = job.script().withCuts(List.copyOf(cuts)).clearDisconnectedPhotoReuse();
		if (local != null) script = local.resolve(job.id(), script);
		boolean pendingPhotos = job.needsPhotoWork(script, local != null);
		boolean saved = jobs.replacePhoto(job, owner, script, index, pendingPhotos);
		if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return queries.view(job.id(), owner);
	}

	private Studio.Job editablePhoto(UUID id, Principal user, int index) {
		var job = queries.load(id, users.idForSubject(user.getName()));
		if (!job.scriptEditable()) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (index < 0 || index >= job.script().cuts().size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return job;
	}

	private StudioReferences.Choice findChoice(Studio.Job job, int index, String choiceId) {
		if (job.general()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		if (local == null) destinations.require(job.prompt());
		try {
			var generated = local == null ? null : references.generatedChoice(job, index);
			if (generated != null && generated.id().equals(choiceId)) return generated;
			var choice = local == null || local.lookupEnabled() ? references.choice(job, index, choiceId) : null;
			if (choice == null && local != null) {
				choice = local.choices(job, index).stream().filter(c -> c.id().equals(choiceId)).findFirst().orElse(null);
			}
			if (choice == null || choice.photo().titleCard()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
			return choice;
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}
}
