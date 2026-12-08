package com.trendswhat.hypebe.studio;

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
import java.util.stream.Stream;

import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
class StudioReferences {
	record Choice(String id, Studio.Photo photo) {}

	private static final TypeReference<List<Choice>> CHOICES = new TypeReference<>() {};
	private final PlacePhotos places;
	private final StudioFiles files;
	private final ObjectMapper json;

	StudioReferences(PlacePhotos places, StudioFiles files, ObjectMapper json) {
		this.places = places;
		this.files = files;
		this.json = json;
	}

	Studio.Script resolve(UUID flow, Studio.Script script) {
		return resolve(flow, script, progress -> true).orElseThrow();
	}

	Optional<Studio.Script> resolve(UUID flow, Studio.Script script, Predicate<Studio.Script> saveProgress) {
		var cuts = new ArrayList<>(script.cuts());
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null) {
				if (!Files.isRegularFile(files.photo(flow, index, cut.photo()))) files.savePhoto(flow, cut.photo());
				var found = reserve(flow, index, cut.photo(), urls, fingerprints);
				cuts.set(index, cut.withPhoto(found));
			}
		}
		var options = new HashMap<String, Iterator<Studio.Photo>>();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null) continue;
			var key = cut.place().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
			var candidates = options.computeIfAbsent(key, ignored -> places.candidates(cut.place()).iterator());
			while (candidates.hasNext()) {
				var photo = candidates.next();
				if (!urls.contains(photo.url()) && files.savePhoto(flow, photo)) {
					var found = reserve(flow, index, photo, urls, fingerprints);
					if (found != null) {
						cuts.set(index, cut.withPhoto(found));
						var progress = new Studio.Script(script.title(), script.musicStyle(), List.copyOf(cuts));
						if (!saveProgress.test(progress)) return Optional.empty();
						break;
					}
				}
			}
		}
		return Optional.of(new Studio.Script(script.title(), script.musicStyle(), List.copyOf(cuts)));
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
			var photo = script.cuts().get(index).photo();
			if (photo == null || reserve(flow, index, photo, urls, fingerprints) == null) return false;
		}
		return true;
	}

	private Studio.Photo reserve(UUID flow, int index, Studio.Photo photo, Set<String> urls, Set<String> fingerprints) {
		if (urls.contains(photo.url())) return null;
		var fingerprint = files.photoFingerprint(flow, index, photo);
		if (fingerprint == null || (photo.contentHash() != null && !photo.contentHash().equals(fingerprint))
				|| !fingerprints.add(fingerprint)) return null;
		urls.add(photo.url());
		return photo.withHash(fingerprint);
	}
}
