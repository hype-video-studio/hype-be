package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.dto.StudioPhotoDtos.PhotoChoiceRequest;
import com.trendswhat.hypebe.studio.dto.StudioPhotoDtos.PhotoMenu;
import com.trendswhat.hypebe.studio.dto.StudioPhotoDtos.PhotoRetryRequest;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Service;

import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;

@Service
public class StudioPhotoService {
	private final StudioRepository jobs;
	private final StudioFiles files;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;
	private final StudioQueries queries;

	public StudioPhotoService(StudioRepository jobs, StudioFiles files,
			StudioReferences references, Optional<LocalStoryboards> local, TravelDestinations destinations,
			StudioQueries queries) {
		this.jobs = jobs;
		this.files = files;
		this.references = references;
		this.local = local.orElse(null);
		this.destinations = destinations;
		this.queries = queries;
	}

	public Path photo(UUID id, int index, long owner) {
		var job = queries.load(id, owner);
		if (job.script() == null || index < 0 || index >= job.script().cuts().size()) {
			throw DomainException.missing();
		}
		var photo = job.script().cuts().get(index).photo();
		if (photo == null) throw DomainException.missing();
		var path = files.photo(id, photo);
		if (!Files.isRegularFile(path) && (local != null || !files.savePhoto(id, photo))) {
			throw DomainException.missing();
		}
		return path;
	}

	public PhotoMenu savedPhotoChoices(UUID id, int index, long owner, String csrf) {
		var job = editablePhoto(id, owner, index);
		var generated = local == null ? null : references.generatedChoice(job, index);
		var choices = photoChoices(job, index, true, generated);
		var light = ShotLight.forCut(job.script().cuts().get(index));
		boolean enabled = local != null && local.lookupEnabled() && job.localPipeline()
				&& references.imageGenerationAvailable();
		return new PhotoMenu(
				choices, csrf, light.label(), generated == null ? null : generated.id(), enabled);
	}

	public List<PhotoChoice> photoChoices(UUID id, int index, long owner) {
		var job = editablePhoto(id, owner, index);
		var generated = local == null ? null : references.generatedChoice(job, index);
		return photoChoices(job, index, false, generated);
	}

	private List<PhotoChoice> photoChoices(Studio.Job job, int index, boolean quick,
			PhotoChoice generated) {
		var cut = job.script().cuts().get(index);
		var light = ShotLight.forCut(cut);
		if (job.general()) return List.of();
		var options = new java.util.LinkedHashMap<String, PhotoChoice>();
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
					} catch (TravelDestination.Required unregistered) {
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
			throw DomainException.unavailable();
		}
	}

	private final java.util.Set<String> generatingPhotos = java.util.concurrent.ConcurrentHashMap.newKeySet();

	public PhotoChoice generatePhoto(UUID id, int index, long owner, PhotoChoiceRequest request) {
		var job = editablePhoto(id, owner, index);
		if (!job.scriptRevision().equals(request.revision())) throw DomainException.conflict();
		if (local == null || !local.lookupEnabled() || !job.localPipeline())
			throw DomainException.unavailable();
		var cut = job.script().cuts().get(index);
		// No place, model, prompt, endpoint or arbitrary reference may be specified by the requester.
		destinations.require(job.prompt());
		destinations.place(cut.place());
		if (job.script().cuts().size() > Studio.MAX_CUTS || !TravelBrief.allowed(cut.scene())
				|| !TravelBrief.allowed(cut.motion()) || !TravelBrief.allowed(cut.title()))
			throw new ProviderMedia.Unsupported();
		var active = id + "/" + index;
		if (!generatingPhotos.add(active)) throw DomainException.conflict();
		try {
			var cached = references.generatedChoice(job, index);
			if (cached != null) return cached;
			if (!references.imageGenerationAvailable()) throw DomainException.unavailable();
			if (!jobs.reservePhotoChoice(job, owner))
				throw DomainException.limitReached();
			var result = references.createChoice(job, index);
			if (result == null) throw new DomainException(DomainException.Reason.PROVIDER_FAILURE);
			var current = editablePhoto(id, owner, index);
			if (!request.revision().equals(current.scriptRevision())) throw DomainException.conflict();
			return result;
		} finally {
			generatingPhotos.remove(active);
		}
	}

	public Path photoChoicePreview(UUID id, int index, String choiceId, long owner) {
		var job = editablePhoto(id, owner, index);
		var choice = findChoice(job, index, choiceId);
		return files.photo(id, choice.photo());
	}

	public StudioDtos.View choosePhoto(UUID id, int index, String choiceId, long owner, PhotoChoiceRequest request) {
		var job = editablePhoto(id, owner, index);
		if (!job.scriptRevision().equals(request.revision())) throw DomainException.conflict();
		if ("previous".equals(choiceId)) {
			var previous = jobs.previousPhoto(job, index)
					.orElseThrow(DomainException::conflict);
			if (previous.titleCard()) throw DomainException.conflict();
			var hash = files.photoFingerprint(id, previous);
			if (hash == null || (previous.contentHash() != null && !hash.equals(previous.contentHash()))) {
				throw DomainException.conflict();
			}
			return replacePhoto(job, owner, index, previous.withHash(hash));
		}
		var choice = findChoice(job, index, choiceId);
		if (!choice.photo().contentHash().equals(files.photoFingerprint(id, choice.photo()))) {
			throw DomainException.conflict();
		}
		return replacePhoto(job, owner, index, choice.photo().picked());
	}

	public StudioDtos.View uploadPhoto(UUID id, int index, String revision, long owner, long length, InputStreamSource source) {
		var job = editablePhoto(id, owner, index);
		if (!job.scriptRevision().equals(revision)) throw DomainException.conflict();
		if (length > Studio.MAX_PHOTO_BYTES) {
			throw new DomainException(DomainException.Reason.MEDIA_TOO_LARGE);
		}
		Studio.Photo photo;
		try (var input = source.getInputStream()) {
			photo = files.saveLocalPhoto(id, input, Studio.PhotoOrigin.UPLOAD, null);
		} catch (IOException ex) {
			throw DomainException.processingFailed();
		}
		return replacePhoto(job, owner, index, photo);
	}

	public StudioDtos.Submission retryPhotos(UUID id, long owner, PhotoRetryRequest request) {
		var job = queries.load(id, owner);
		if (job.status() == SCRIPT_PENDING && job.script() != null) {
			return new StudioDtos.Submission(queries.view(job), true);
		}
		if (!job.scriptEditable() || !job.scriptRevision().equals(request.revision()))
			throw DomainException.conflict();
		var script = job.script();
		if (request.includeCards() && local != null) {
			// Old projects keep their original cards unless this action was requested on an editable copy.
			script = script.withCuts(script.cuts().stream().map(cut ->
					cut.photo() != null && cut.photo().titleCard() ? cut.withPhoto(null) : cut).toList());
		}
		if (script.cuts().stream().allMatch(cut -> cut.photo() != null)) throw DomainException.conflict();
		if (local != null) {
			destinations.require(job.prompt());
			var resolved = local.resolve(id, script);
			boolean pending = resolved.cuts().stream().anyMatch(cut -> cut.photo() == null);
			boolean saved = pending ? jobs.updateScriptAndPrepare(job, owner, resolved) : jobs.updateScript(job, owner, resolved);
			if (!saved) throw DomainException.conflict();
			var result = queries.view(id, owner);
			return new StudioDtos.Submission(result, pending);
		}
		ProviderMedia.check(destinations, job, job.script());
		if (!jobs.queueReferenceRetry(job, owner)) throw DomainException.conflict();
		return new StudioDtos.Submission(queries.view(id, owner), true);
	}

	public static final class DuplicateReference extends RuntimeException {
		public final int number;
		DuplicateReference(int number) { this.number = number; }
	}

	private StudioDtos.View replacePhoto(Studio.Job job, long owner, int index, Studio.Photo photo) {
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
		if (!saved) throw DomainException.conflict();
		return queries.view(job.id(), owner);
	}

	private Studio.Job editablePhoto(UUID id, long owner, int index) {
		var job = queries.load(id, owner);
		if (!job.scriptEditable()) throw DomainException.conflict();
		if (index < 0 || index >= job.script().cuts().size()) throw DomainException.missing();
		return job;
	}

	private PhotoChoice findChoice(Studio.Job job, int index, String choiceId) {
		if (job.general()) throw DomainException.missing();
		if (local == null) destinations.require(job.prompt());
		try {
			var generated = local == null ? null : references.generatedChoice(job, index);
			if (generated != null && generated.id().equals(choiceId)) return generated;
			var choice = local == null || local.lookupEnabled() ? references.choice(job, index, choiceId) : null;
			if (choice == null && local != null) {
				choice = local.choices(job, index).stream().filter(c -> c.id().equals(choiceId)).findFirst().orElse(null);
			}
			if (choice == null || choice.photo().titleCard()) throw DomainException.missing();
			return choice;
		} catch (IOException ex) {
			throw DomainException.unavailable();
		}
	}
}
