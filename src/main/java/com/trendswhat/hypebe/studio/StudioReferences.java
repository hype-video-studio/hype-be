package com.trendswhat.hypebe.studio;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

@Component
class StudioReferences {
	private final PlacePhotos places;
	private final StudioFiles files;

	StudioReferences(PlacePhotos places, StudioFiles files) {
		this.places = places;
		this.files = files;
	}

	Studio.Script resolve(UUID flow, Studio.Script script) {
		var cuts = new ArrayList<>(script.cuts());
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			if (cut.photo() != null && !reserve(flow, index, cut.photo(), urls, fingerprints)) {
				cuts.set(index, cut.withPhoto(null));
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
				if (!urls.contains(photo.url()) && files.savePhoto(flow, photo)
						&& reserve(flow, index, photo, urls, fingerprints)) {
					cuts.set(index, cut.withPhoto(photo));
					break;
				}
			}
		}
		return new Studio.Script(script.title(), script.musicStyle(), List.copyOf(cuts));
	}

	boolean complete(UUID flow, Studio.Script script) {
		var urls = new HashSet<String>();
		var fingerprints = new HashSet<String>();
		for (int index = 0; index < script.cuts().size(); index++) {
			var photo = script.cuts().get(index).photo();
			if (photo == null || !reserve(flow, index, photo, urls, fingerprints)) return false;
		}
		return true;
	}

	private boolean reserve(UUID flow, int index, Studio.Photo photo, Set<String> urls, Set<String> fingerprints) {
		if (urls.contains(photo.url())) return false;
		var fingerprint = files.photoFingerprint(flow, index, photo);
		if (fingerprint == null || !fingerprints.add(fingerprint)) return false;
		urls.add(photo.url());
		return true;
	}
}
