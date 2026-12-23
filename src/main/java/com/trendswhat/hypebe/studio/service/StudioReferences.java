package com.trendswhat.hypebe.studio.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import com.trendswhat.hypebe.studio.domain.PhotoDirection;
import com.trendswhat.hypebe.studio.domain.ReferenceImageGenerator;
import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
public class StudioReferences {
	private static final Logger log = LoggerFactory.getLogger(StudioReferences.class);
	private static final TypeReference<List<PhotoChoice>> CHOICES = new TypeReference<>() {};
	private final PlacePhotos places;
	private final StudioFiles files;
	private final ObjectMapper json;
	private final ReferenceImageGenerator images;

	public StudioReferences(PlacePhotos places, StudioFiles files, ObjectMapper json, ReferenceImageGenerator images) {
		this.places = places;
		this.files = files;
		this.json = json;
		this.images = images;
	}

	public List<ScriptGenerator.PhotoInput> storyboardPhotos(UUID flow, List<String> itinerary) {
		if (itinerary.isEmpty()) return List.of();
		var lookups = itinerary.stream().distinct().limit(Studio.MAX_CUTS)
				.<Callable<ScriptGenerator.PhotoInput>>map(place -> () -> storyboardPhoto(flow, place)).toList();
		var executor = Executors.newVirtualThreadPerTaskExecutor();
		try {
			var pending = executor.invokeAll(lookups, 4, TimeUnit.SECONDS);
			var hashes = new HashSet<String>();
			return pending.stream().filter(task -> task.state() == Future.State.SUCCESS)
					.map(Future::resultNow).filter(java.util.Objects::nonNull)
					.filter(input -> hashes.add(input.photo().contentHash())).toList();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Storyboard preparation was interrupted", interrupted);
		} finally {
			executor.shutdownNow();
		}
	}

	private ScriptGenerator.PhotoInput storyboardPhoto(UUID flow, String place) throws IOException {
		for (var photo : places.snapshot(place).stream().limit(2).toList()) {
			if (photo.origin() != null || !files.savePhoto(flow, photo)) continue;
			var hash = files.photoFingerprint(flow, photo);
			if (hash != null) {
				return new ScriptGenerator.PhotoInput(place, photo.withHash(hash), files.storyboardPhoto(flow, photo));
			}
		}
		return null;
	}

	Studio.Script resolve(UUID flow, Studio.Script script) {
		return resolve(flow, script, progress -> true, false).orElseThrow();
	}

	Optional<Studio.Script> resolve(UUID flow, Studio.Script script, Predicate<Studio.Script> saveProgress) {
		return resolve(flow, script, saveProgress, true);
	}

	private Optional<Studio.Script> resolve(UUID flow, Studio.Script script, Predicate<Studio.Script> saveProgress,
			boolean generateMissing) {
		var cuts = new ArrayList<>(script.cuts());
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null) {
				if (index > 0 && cut.continuesFrom(cuts.get(index - 1))) {
					cuts.set(index, cut.withPhoto(cuts.get(index - 1).photo()));
					continue;
				}
				if (!Files.isRegularFile(files.photo(flow, cut.photo()))) files.savePhoto(flow, cut.photo());
				var found = reserve(flow, cut.photo(), urls, fingerprints);
				cuts.set(index, cut.withPhoto(found));
			}
		}
		record Lookup(String place, ShotLight light) {}
		var options = new HashMap<Lookup, Iterator<Studio.Photo>>();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null) continue;
			var shared = precedingPhoto(cuts, index);
			if (shared != null) {
				cuts.set(index, cut.withPhoto(shared));
				if (!saveProgress.test(script.withCuts(List.copyOf(cuts)))) return Optional.empty();
				continue;
			}
			var light = ShotLight.forCut(cut);
			var key = new Lookup(cut.place().replaceAll("\\s+", "").toLowerCase(Locale.ROOT), light);
			var candidates = options.computeIfAbsent(key, ignored -> (light.specified()
					? places.candidates(cut.place(), light) : places.candidates(cut.place())).iterator());
			while (candidates.hasNext()) {
				var photo = candidates.next();
				if (!urls.contains(photo.url()) && files.savePhoto(flow, photo)
						&& light.matches(photo, files.photo(flow, photo))) {
					var found = reserve(flow, photo, urls, fingerprints);
					if (found != null) {
						cuts.set(index, cut.withPhoto(found));
						var progress = script.withCuts(List.copyOf(cuts));
						if (!saveProgress.test(progress)) return Optional.empty();
						break;
					}
				}
			}
		}
		if (generateMissing && images.available()) {
			for (int index = 0; index < cuts.size(); index++) {
				var cut = cuts.get(index);
				if (cut.photo() != null) continue;
				var accepted = precedingPhoto(cuts, index);
				if (accepted == null) {
					var generated = generate(flow, index, cut);
					if (generated == null) break;
					accepted = reserve(flow, generated, urls, fingerprints);
				}
				if (accepted != null) {
					cuts.set(index, cut.withPhoto(accepted));
					if (!saveProgress.test(script.withCuts(List.copyOf(cuts)))) {
						return Optional.empty();
					}
				}
			}
		}
		return Optional.of(script.withCuts(List.copyOf(cuts)));
	}

	// General films have no tourism lookup. Only the original server draft supplies image prompts.
	Optional<Studio.Script> resolveGeneral(UUID flow, Studio.Script script, Studio.Script original,
			Predicate<Studio.Script> saveProgress) throws IOException {
		if (original == null || !images.available()) return Optional.of(script);
		var cuts = new ArrayList<>(script.cuts());
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null) continue;
			var photo = precedingPhoto(cuts, index);
			if (photo == null) {
				var source = original.cuts().stream().filter(c -> c.scene().equals(cut.scene())).findFirst();
				if (source.isEmpty()) continue;
				var key = Studio.digest(("scene-v1\n" + images.id() + "\n" + source.get().scene()).getBytes(StandardCharsets.UTF_8));
				photo = files.generatedPhoto(flow, key);
				if (photo == null) photo = files.saveLocalPhoto(flow, new ByteArrayInputStream(images.generateScene(source.get())),
						Studio.PhotoOrigin.AI, key);
			}
			cuts.set(index, cut.withPhoto(photo));
			if (!saveProgress.test(script.withCuts(List.copyOf(cuts)))) return Optional.empty();
		}
		return Optional.of(script.withCuts(List.copyOf(cuts)));
	}

	private static Studio.Photo precedingPhoto(List<Studio.Cut> cuts, int index) {
		if (index == 0) return null;
		var previous = cuts.get(index - 1);
		return cuts.get(index).continuesMotionFrom(previous) ? previous.photo() : null;
	}

	private String generationKey(int index, Studio.Cut cut) {
		return key("travel-v2:" + images.id(), index, cut);
	}

	private static String key(String purpose, int index, Studio.Cut cut) {
		// Only provider-visible cues affect reuse. A private note or subtitle edit does not buy a new image.
		return Studio.digest(("%s\n%d\n%s\n%s".formatted(purpose, index, cut.place(), PhotoDirection.from(cut)))
				.getBytes(StandardCharsets.UTF_8));
	}

	Studio.Photo cachedGeneration(UUID flow, int index, Studio.Cut cut) {
		var current = files.generatedPhoto(flow, generationKey(index, cut));
		if (current != null) return current;
		// Keep a paid image from the previous release when its original framing and light still fit.
		var legacy = Studio.digest(("travel-v1\n%s\n%d\n%s\n%s".formatted(images.id(), index, cut.place(),
				TravelBrief.cues(cut.scene() + " " + cut.motion()))).getBytes(StandardCharsets.UTF_8));
		var photo = files.generatedPhoto(flow, legacy);
		if (photo == null) return null;
		var view = PhotoDirection.from(cut);
		return view.details().isEmpty() && view.light().matches(photo, files.photo(flow, photo)) ? photo : null;
	}

	public boolean imageGenerationAvailable() { return images.available(); }

	Studio.Photo generate(UUID flow, int index, Studio.Cut cut) {
		var existing = cachedGeneration(flow, index, cut);
		return existing != null ? existing : generate(flow, cut, generationKey(index, cut));
	}

	// One optional alternative per shot, separate from the automatic image on the storyboard.
	// Its file is also its receipt across tab reloads and service restarts.
	public PhotoChoice generatedChoice(Studio.Job job, int index) {
		var cut = job.script().cuts().get(index);
		var photo = files.generatedPhoto(job.id(), key("alternative-v1", index, cut));
		return photo == null ? null : new PhotoChoice(StudioFiles.photoKey(photo), photo).forLight(ShotLight.forCut(cut));
	}

	public PhotoChoice createChoice(Studio.Job job, int index) {
		var cut = job.script().cuts().get(index);
		var photo = generate(job.id(), cut, key("alternative-v1", index, cut));
		return photo == null ? null : new PhotoChoice(StudioFiles.photoKey(photo), photo).forLight(ShotLight.forCut(cut));
	}

	private Studio.Photo generate(UUID flow, Studio.Cut cut, String key) {
		try {
			var cached = files.generatedPhoto(flow, key);
			return cached != null ? cached : files.saveLocalPhoto(flow, new ByteArrayInputStream(images.generate(cut)),
					Studio.PhotoOrigin.AI, key);
		} catch (IOException | RuntimeException ex) {
			log.warn("Reference image generation failed for flow {} ({})", flow, ex.getClass().getSimpleName());
			return null;
		}
	}

	public List<PhotoChoice> cachedChoices(Studio.Job job, int index) throws IOException {
		var choices = readChoices(job, index);
		return choices == null ? List.of() : choices;
	}

	public List<PhotoChoice> choices(Studio.Job job, int index) throws IOException {
		var cached = readChoices(job, index);
		if (cached != null) return cached;
		var cut = job.script().cuts().get(index);
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int i = 0; i < job.script().cuts().size(); i++) {
			var other = job.script().cuts().get(i).photo();
			if (i != index && other != null) reserve(job.id(), other, urls, fingerprints);
		}
		var options = new ArrayList<PhotoChoice>();
		var light = ShotLight.forCut(cut);
		var stream = Stream.concat(Stream.ofNullable(cut.photo()).filter(photo -> !photo.titleCard()),
				light.specified() ? places.candidates(cut.place(), light) : places.candidates(cut.place()));
		var iterator = stream.limit(16).iterator();
		while (options.size() < 6 && iterator.hasNext()) {
			var photo = iterator.next();
			if (photo.titleCard() || urls.contains(photo.url()) || !files.savePhoto(job.id(), photo)) continue;
			if (photo != cut.photo() && !light.matches(photo, files.photo(job.id(), photo))) continue;
			var found = reserve(job.id(), photo, urls, fingerprints);
			if (found != null) options.add(new PhotoChoice(StudioFiles.photoKey(found), found).forLight(light));
		}
		if (options.isEmpty()) return List.of();
		var path = files.photoChoices(job.id(), job.scriptRevision(), index);
		Files.createDirectories(path.getParent());
		var staged = Files.createTempFile(path.getParent(), "choices-", ".json");
		try {
			Files.writeString(staged, json.writeValueAsString(options));
			Files.move(staged, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(staged);
		}
		return List.copyOf(options);
	}

	public PhotoChoice choice(Studio.Job job, int index, String id) throws IOException {
		var cached = readChoices(job, index);
		if (cached == null) return null;
		return cached.stream().filter(option -> option.id().equals(id)).findFirst().orElse(null);
	}

	private List<PhotoChoice> readChoices(Studio.Job job, int index) throws IOException {
		var path = files.photoChoices(job.id(), job.scriptRevision(), index);
		if (!Files.isRegularFile(path)) return null;
		var cut = job.script().cuts().get(index);
		var light = ShotLight.forCut(cut);
		var saved = json.readValue(Files.readString(path), CHOICES);
		// Old choice files can contain title cards and predate time-of-day matching.
		var valid = saved.stream().filter(c -> !c.photo().titleCard())
				.filter(c -> Files.isRegularFile(files.photo(job.id(), c.photo())))
				.filter(c -> !light.specified() || light.label().equals(c.timeOfDay()) ||
						(cut.photo() != null && c.photo().url().equals(cut.photo().url())) ||
						light.matches(c.photo(), files.photo(job.id(), c.photo())))
				.map(c -> c.forLight(light)).toList();
		return valid.isEmpty() ? null : valid;
	}

	public boolean complete(UUID flow, Studio.Script script) {
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int index = 0; index < script.cuts().size(); index++) {
			var cut = script.cuts().get(index);
			if (index > 0 && cut.continuesFrom(script.cuts().get(index - 1))) continue;
			var photo = cut.photo();
			if (photo == null || reserve(flow, photo, urls, fingerprints) == null) return false;
		}
		return true;
	}

	Studio.Photo reserve(UUID flow, Studio.Photo photo, Set<String> urls, Set<String> fingerprints) {
		if (urls.contains(photo.url())) return null;
		var fingerprint = files.photoFingerprint(flow, photo);
		if (fingerprint == null || (photo.contentHash() != null && !photo.contentHash().equals(fingerprint))
				|| !fingerprints.add(fingerprint)) return null;
		urls.add(photo.url());
		return photo.withHash(fingerprint);
	}
}
