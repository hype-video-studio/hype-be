package com.trendswhat.hypebe.flow.controller;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.LocalPlaceSearch;
import com.trendswhat.hypebe.flow.service.LocalPlaces;
import com.trendswhat.hypebe.flow.service.TravelBrief;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalGalleryController {
	private final LocalPlaces places;
	private final LocalPlaceSearch search;
	private final FlowRepository flows;
	private final Users users;

	LocalGalleryController(LocalPlaces places, LocalPlaceSearch search, FlowRepository flows, Users users) {
		this.places = places;
		this.search = search;
		this.flows = flows;
		this.users = users;
	}

	@GetMapping("/api/flows/{id}/studio/places")
	ResponseEntity<List<LocalPlaceSearch.Option>> options(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestParam(defaultValue = "") String q) {
		if (q.length() > 100 || !TravelBrief.allowed(q)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var flow = flows.findByIdAndOwner(id, users.idForSubject(user.getSubject()))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(search.find(flow.ideas(), q));
	}

	@GetMapping("/api/flows/place-photos/{id}")
	ResponseEntity<Resource> preview(@PathVariable long id) {
		var photo = places.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
				.cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate()).body(photo.resource());
	}
}
