package com.trendswhat.hypebe.flow.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Only bundled pictures can illustrate a cut. Tourism records elsewhere provide names and locality. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalPlaceSearch {
	public record Option(String name, String area, Long photoId) {}

	private final LocalPlaces gallery;
	private final CityPromotionCatalog catalog;

	LocalPlaceSearch(LocalPlaces gallery, CityPromotionCatalog catalog) {
		this.gallery = gallery;
		this.catalog = catalog;
	}

	public List<Option> find(List<FlowIdeas.Idea> ideas, String query) {
		var term = compact(query);
		var options = new LinkedHashMap<String, Option>();
		if (ideas != null) {
			for (var idea : ideas) {
				var stops = idea.treatment() == null ? idea.itinerary() : idea.treatment().choices();
				for (var name : stops) {
					if (term.isEmpty() || compact(name).contains(term)) add(options, name, "");
				}
			}
		}
		if (term.isEmpty()) return options.values().stream().limit(24).toList();
		for (var place : gallery.all()) {
			if (compact(place.label()).contains(term) || compact(place.city() + place.label()).contains(term))
				add(options, place.label(), place.city());
		}
		if (term.length() >= 2) {
			for (var entry : catalog.searchForEditor(query.strip())) add(options, entry.name(), entry.area());
		}
		return options.values().stream()
				.sorted(java.util.Comparator.comparing((Option item) -> !compact(item.name()).equals(term))
						.thenComparing(item -> item.photoId() == null))
				.limit(24).toList();
	}

	private void add(Map<String, Option> options, String name, String area) {
		if (name.isBlank() || name.length() > 100) return;
		var item = gallery.find(name)
				.map(photo -> new Option(photo.label(), photo.city(), photo.id()))
				.orElseGet(() -> new Option(name, area, null));
		options.merge(item.name(), item, (previous, next) -> previous.area().isEmpty() ? next : previous);
	}

	private static String compact(String text) {
		return text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
	}
}
