package com.trendswhat.hypebe.flow.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
	private final Map<Long, Place> byId;
	private final Map<String, Place> byName;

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
		byId = Map.copyOf(read);
		var names = new LinkedHashMap<String, Place>();
		for (Place place : places) {
			names.put(place.title(), place);
			names.put(place.label(), place);
		}
		byName = Map.copyOf(names);
	}

	public Optional<Place> find(long id) { return Optional.ofNullable(byId.get(id)); }
	public Optional<Place> find(String name) {
		return Optional.ofNullable(byName.get(name));
	}
	List<Place> all() { return places; }
}
