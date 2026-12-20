package com.trendswhat.hypebe.studio;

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
import java.util.Optional;
import java.util.function.Predicate;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.trendswhat.hypebe.flow.service.TravelBrief;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
class StudioReferences {
	record Choice(String id, Studio.Photo photo) {}

	private static final Logger log = LoggerFactory.getLogger(StudioReferences.class);
	private static final TypeReference<List<Choice>> CHOICES = new TypeReference<>() {};
	private final PlacePhotos places;
	private final StudioFiles files;
	private final ObjectMapper json;
	private final ReferenceImageGenerator images;

	StudioReferences(PlacePhotos places, StudioFiles files, ObjectMapper json, ReferenceImageGenerator images) {
		this.places = places;
		this.files = files;
		this.json = json;
		this.images = images;
	}

	List<ScriptGenerator.PhotoInput> storyboardPhotos(UUID flow, List<String> itinerary) {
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
			var hash = files.photoFingerprint(flow, 0, photo);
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
				if (!Files.isRegularFile(files.photo(flow, index, cut.photo()))) files.savePhoto(flow, cut.photo());
				var found = reserve(flow, index, cut.photo(), urls, fingerprints);
				cuts.set(index, cut.withPhoto(found));
			}
		}
		var options = new HashMap<String, Iterator<Studio.Photo>>();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null) continue;
			var shared = precedingPhoto(cuts, index);
			if (shared != null) {
				cuts.set(index, cut.withPhoto(shared));
				if (!saveProgress.test(script.withCuts(List.copyOf(cuts)))) return Optional.empty();
				continue;
			}
			var key = cut.place().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
			var candidates = options.computeIfAbsent(key, ignored -> places.candidates(cut.place()).iterator());
			while (candidates.hasNext()) {
				var photo = candidates.next();
				if (!urls.contains(photo.url()) && files.savePhoto(flow, photo)) {
					var found = reserve(flow, index, photo, urls, fingerprints);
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
					accepted = reserve(flow, index, generated, urls, fingerprints);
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

	private static Studio.Photo precedingPhoto(List<Studio.Cut> cuts, int index) {
		if (index == 0) return null;
		var previous = cuts.get(index - 1);
		return cuts.get(index).continuesMotionFrom(previous) ? previous.photo() : null;
	}

	private String generationKey(int index, Studio.Cut cut) {
		// Use the actual provider input for reuse. A change to a local title or note
		// must not cause another paid generation of the same picture.
		return Studio.digest(("travel-v1\n%s\n%d\n%s\n%s".formatted(images.id(), index, cut.place(),
				TravelBrief.cues(cut.scene() + " " + cut.motion()))).getBytes(StandardCharsets.UTF_8));
	}

	Studio.Photo cachedGeneration(UUID flow, int index, Studio.Cut cut) {
		return files.generatedPhoto(flow, generationKey(index, cut));
	}

	boolean imageGenerationAvailable() { return images.available(); }

	Studio.Photo generate(UUID flow, int index, Studio.Cut cut) {
		var key = generationKey(index, cut);
		try {
			var cached = files.generatedPhoto(flow, key);
			return cached != null ? cached : files.saveLocalPhoto(flow, new ByteArrayInputStream(images.generate(cut)),
					Studio.PhotoOrigin.AI, key);
		} catch (IOException | RuntimeException ex) {
			log.warn("Reference image generation failed for flow {} cut {} ({})", flow, index, ex.getClass().getSimpleName());
			return null;
		}
	}

	List<Choice> choices(Studio.Job job, int index) throws IOException {
		var cached = readChoices(job, index);
		if (cached != null) return cached;
		var cut = job.script().cuts().get(index);
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int i = 0; i < job.script().cuts().size(); i++) {
			var other = job.script().cuts().get(i).photo();
			if (i != index && other != null) reserve(job.id(), i, other, urls, fingerprints);
		}
		var options = new ArrayList<Choice>();
		var stream = Stream.concat(Stream.ofNullable(cut.photo()),
				Stream.of(cut.place()).flatMap(places::candidates));
		var iterator = stream.limit(16).iterator();
		while (options.size() < 6 && iterator.hasNext()) {
			var photo = iterator.next();
			if (urls.contains(photo.url()) || !files.savePhoto(job.id(), photo)) continue;
			var found = reserve(job.id(), index, photo, urls, fingerprints);
			if (found != null) options.add(new Choice(Studio.digest(found.url().getBytes(StandardCharsets.UTF_8)), found));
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

	Choice choice(Studio.Job job, int index, String id) throws IOException {
		var cached = readChoices(job, index);
		if (cached == null) return null;
		return cached.stream().filter(option -> option.id().equals(id)).findFirst().orElse(null);
	}

	private List<Choice> readChoices(Studio.Job job, int index) throws IOException {
		var path = files.photoChoices(job.id(), job.scriptRevision(), index);
		return Files.isRegularFile(path) ? json.readValue(Files.readString(path), CHOICES) : null;
	}

	boolean complete(UUID flow, Studio.Script script) {
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int index = 0; index < script.cuts().size(); index++) {
			var cut = script.cuts().get(index);
			if (index > 0 && cut.continuesFrom(script.cuts().get(index - 1))) continue;
			var photo = cut.photo();
			if (photo == null || reserve(flow, index, photo, urls, fingerprints) == null) return false;
		}
		return true;
	}

	Studio.Photo reserve(UUID flow, int index, Studio.Photo photo, Set<String> urls, Set<String> fingerprints) {
		if (urls.contains(photo.url())) return null;
		var fingerprint = files.photoFingerprint(flow, index, photo);
		if (fingerprint == null || (photo.contentHash() != null && !photo.contentHash().equals(fingerprint))
				|| !fingerprints.add(fingerprint)) return null;
		urls.add(photo.url());
		return photo.withHash(fingerprint);
	}
}
