package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** A small, ordered selection of Type 1 tourism photos. A project never supplies a path or a URL. */
@Component
public class LocalPlaces {
	public record Place(String city, long id, String title, String source) {
		public ClassPathResource resource() { return new ClassPathResource("studio/places/" + id + ".jpg"); }
		public String label() { return title.split(" \\[", 2)[0]; }
	}
	private final List<Place> places;

	LocalPlaces() throws IOException {
		var index = new ClassPathResource("studio/places/index.tsv").getContentAsString(StandardCharsets.UTF_8);
		var read = new LinkedHashMap<Long, Place>();
		for (var line : index.lines().toList()) {
			var columns = line.split("\t");
			var place = new Place(columns[0], Long.parseLong(columns[1]), columns[2], columns[3]);
			if (!place.resource().exists() || read.putIfAbsent(place.id(), place) != null)
				throw new IOException("Missing or duplicate local place " + place.id());
		}
		places = List.copyOf(read.values());
	}

	public Optional<Place> find(long id) { return places.stream().filter(place -> place.id() == id).findFirst(); }
	public Optional<Place> find(String name) {
		return places.stream().filter(place -> place.title().equals(name) || place.label().equals(name)).findFirst();
	}
	List<Place> all() { return places; }
}
