package com.trendswhat.hypebe.studio;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.trendswhat.hypebe.flow.service.TravelDestinations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** A provider draft is only requested for an explicit OpenAI selection in this queue. */
@Component
@ConditionalOnProperty(name = "studio.local-photos.enabled", havingValue = "true")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalPhotoWorker {
	private static final Logger log = LoggerFactory.getLogger(LocalPhotoWorker.class);
	private final StudioRepository jobs;
	private final TravelDestinations destinations;
	private final PlacePhotos places;
	private final StudioFiles files;
	private final StudioReferences references;
	private final StudioProviders providers;
	private final LocalArtwork artwork;

	LocalPhotoWorker(StudioRepository jobs, TravelDestinations destinations, PlacePhotos places,
			StudioFiles files, StudioReferences references, StudioProviders providers, LocalArtwork artwork) {
		this.providers = providers;
		this.artwork = artwork;
		this.jobs = jobs;
		this.destinations = destinations;
		this.places = places;
		this.files = files;
		this.references = references;
		log.info("Registered travel photo lookup enabled, image generator ready: {}", references.imageGenerationAvailable());
	}

	@Scheduled(fixedDelay = 900)
	void work() {
		jobs.claimLocalPhotos().ifPresent(this::prepare);
	}

	void prepare(Studio.Job job) {
		if (!job.localPipeline() || job.status() != Studio.Status.SCRIPT_PENDING) return;
		if (job.script() == null) {
			if (!Studio.LOCAL_OPENAI.equals(job.scriptProvider())) return;
			var draft = StudioDrafts.prepare(job, providers, jobs, references, destinations, "PHOTO_LOOKUP");
			if (draft == null) return;
			try {
				var prepared = artwork.complete(job.id(), draft);
				boolean missing = prepared.cuts().stream().anyMatch(cut -> cut.photo() == null);
				jobs.finish(job, missing ? Studio.Status.SCRIPT_PENDING : Studio.Status.REVIEW,
						prepared, missing ? "PHOTO_LOOKUP" : null, 0);
			} catch (java.io.IOException | RuntimeException failed) {
				// The verified draft is durable. Photo retries must not call the writer again.
				jobs.finish(job, Studio.Status.REVIEW, null, "PHOTO_LOOKUP_FAILED", 0);
			}
			return;
		}
		// A previous process may have lost its lease between a paid submission and the next checkpoint.
		if ("IMAGE_SUBMITTING".equals(job.errorCode())) {
			jobs.finish(job, Studio.Status.REVIEW, null, "IMAGE_RESPONSE_UNCERTAIN", 0);
			return;
		}
		if (!"PHOTO_LOOKUP".equals(job.errorCode())) return;
		try {
			destinations.require(job.prompt());
			if (job.script().cuts().size() > Studio.MAX_CUTS) throw new TravelDestinations.Required();
			resolve(job);
		} catch (TravelDestinations.Required unverified) {
			jobs.finish(job, Studio.Status.REVIEW, null, "PHOTO_UNVERIFIED", 0);
		} catch (RuntimeException unavailable) {
			// Retain every completed checkpoint. Never log provider URLs, headers or response bodies.
			log.warn("Local photo preparation stopped for {} ({})", job.id(), unavailable.getClass().getSimpleName());
			jobs.finish(job, Studio.Status.REVIEW, null, "PHOTO_LOOKUP_FAILED", 0);
		}
	}

	private void resolve(Studio.Job job) {
		var cuts = new ArrayList<>(job.script().cuts());
		var urls = new HashSet<String>();
		var hashes = new HashSet<String>();
		var missing = new ArrayList<Integer>();
		String issue = null;
		for (int i = 0; i < cuts.size(); i++) {
			var source = cuts.get(i).photo();
			if (source != null) references.reserve(job.id(), i, source, urls, hashes);
		}

		// Finish real-photo searches for the entire storyboard before considering any paid calls.
		for (int i = 0; i < cuts.size(); i++) {
			var cut = cuts.get(i);
			if (cut.photo() != null) continue;
			if (i > 0 && cut.continuesMotionFrom(cuts.get(i - 1))) {
				var shared = cuts.get(i - 1).photo();
				if (shared == null) {
					if (missing.contains(i - 1)) missing.add(i);
					continue;
				}
				cuts.set(i, cut.withPhoto(shared));
			} else {
				String verified;
				try {
					verified = destinations.place(cut.place());
				} catch (TravelDestinations.Required unknown) {
					if (issue == null) issue = "PHOTO_UNVERIFIED";
					continue;
				}
				var result = find(job.id(), i, verified, urls, hashes);
				if (result.photo() == null) {
					if (result.failed()) issue = "PHOTO_LOOKUP_FAILED";
					else missing.add(i);
					continue;
				}
				cuts.set(i, cut.withPhoto(result.photo()));
			}
			if (!save(job, cuts, "PHOTO_LOOKUP")) return;
		}

		boolean counted = false;
		for (int i : missing) {
			var cut = cuts.get(i);
			Studio.Photo source;
			if (i > 0 && cut.continuesMotionFrom(cuts.get(i - 1))) {
				source = cuts.get(i - 1).photo();
			} else {
				source = references.cachedGeneration(job.id(), i, cut);
				if (source == null) {
					if (!references.imageGenerationAvailable()) {
						issue = "IMAGE_NOT_CONFIGURED";
						break;
					}
					if (!counted && !jobs.reserveLocalImages(job)) {
						issue = "IMAGE_LIMIT_REACHED";
						break;
					}
					counted = true;
					if (!save(job, cuts, "IMAGE_SUBMITTING")) return;
					source = references.generate(job.id(), i, cut);
				}
				if (source != null) source = references.reserve(job.id(), i, source, urls, hashes);
			}
			if (source == null) {
				issue = "IMAGE_REQUEST_FAILED";
				break;
			}
			cuts.set(i, cut.withPhoto(source));
			if (!save(job, cuts, "PHOTO_LOOKUP")) return;
		}
		jobs.finish(job, Studio.Status.REVIEW, job.script().withCuts(List.copyOf(cuts)), issue, 0);
	}

	private boolean save(Studio.Job job, List<Studio.Cut> cuts, String phase) {
		return jobs.checkpointScript(job, job.script().withCuts(List.copyOf(cuts)), phase);
	}

	private record Search(Studio.Photo photo, boolean failed) {}

	private Search find(UUID id, int index, String place, Set<String> urls, Set<String> hashes) {
		var failed = new boolean[1];
		try (var candidates = places.realPhotos(place, () -> failed[0] = true)) {
			var photos = candidates.limit(16).iterator();
			while (photos.hasNext()) {
				var candidate = photos.next();
				if (urls.contains(candidate.url())) continue;
				if (candidate.origin() != null || !files.savePhoto(id, candidate)) {
					failed[0] = true;
					continue;
				}
				var photo = references.reserve(id, index, candidate, urls, hashes);
				if (photo != null) return new Search(photo, false);
			}
		}
		return new Search(null, failed[0]);
	}
}
