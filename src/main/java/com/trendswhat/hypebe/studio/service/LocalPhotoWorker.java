package com.trendswhat.hypebe.studio.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Prepare licensed references before requesting any missing images from OpenAI. */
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

	@Scheduled(fixedDelay = 300)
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
			if (job.script().cuts().size() > Studio.MAX_CUTS) throw new TravelDestination.Required();
			resolve(job);
		} catch (TravelDestination.Required unverified) {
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
			if (source != null) references.reserve(job.id(), source, urls, hashes);
		}

		// Searches for different places can wait for the network concurrently. At the same place, process
		// shots in script order so each following shot can skip files the previous one has already used.
		var searches = new HashMap<Integer, CompletableFuture<Search>>();
		var byPlace = new HashMap<String, CompletableFuture<Search>>();
		var slots = new Semaphore(3);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int i = 0; i < cuts.size(); i++) {
				var cut = cuts.get(i);
				if (cut.photo() != null || (i > 0 && cut.continuesMotionFrom(cuts.get(i - 1)))) continue;
				String place;
				try {
					place = destinations.place(cut.place());
				} catch (TravelDestination.Required unknown) {
					issue = "PHOTO_UNVERIFIED";
					continue;
				}
				var previous = byPlace.getOrDefault(place, CompletableFuture.completedFuture(null));
				var search = previous.thenApplyAsync(ignored -> {
					slots.acquireUninterruptibly();
					try {
						return find(job.id(), place, ShotLight.forCut(cut), urls, hashes);
					} finally {
						slots.release();
					}
				}, executor);
				searches.put(i, search);
				byPlace.put(place, search);
			}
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
					if (!searches.containsKey(i)) continue;
					var result = searches.get(i).join();
					if (result.photo() == null) {
						if (result.failed()) issue = "PHOTO_LOOKUP_FAILED";
						else missing.add(i);
						continue;
					}
					cuts.set(i, cut.withPhoto(result.photo()));
				}
				if (!save(job, cuts, "PHOTO_LOOKUP")) return;
			}
		}
		// Billable submissions remain serialized with durable checkpoints and a single daily reservation.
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
				if (source != null) source = references.reserve(job.id(), source, urls, hashes);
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

	private Search find(UUID id, String place, ShotLight light, Set<String> urls, Set<String> hashes) {
		var failed = new boolean[1];
		Runnable failure = () -> failed[0] = true;
		try (var candidates = light.specified() ? places.realPhotos(place, light, failure) : places.realPhotos(place, failure)) {
			var photos = candidates.limit(16).iterator();
			while (photos.hasNext()) {
				var candidate = photos.next();
				synchronized (urls) {
					if (urls.contains(candidate.url())) continue;
				}
				if (candidate.origin() != null || !files.savePhoto(id, candidate)) {
					failed[0] = true;
					continue;
				}
				if (!light.matches(candidate, files.photo(id, candidate))) continue;
				synchronized (urls) {
					var photo = references.reserve(id, candidate, urls, hashes);
					if (photo != null) return new Search(photo, false);
				}
			}
		}
		return new Search(null, failed[0]);
	}
}
