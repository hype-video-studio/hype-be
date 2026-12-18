package com.trendswhat.hypebe.flow.controller;

import com.trendswhat.hypebe.flow.service.LocalPlaces;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalGalleryController {
	private final LocalPlaces places;

	LocalGalleryController(LocalPlaces places) { this.places = places; }

	@GetMapping("/api/flows/place-photos/{id}")
	ResponseEntity<Resource> preview(@PathVariable long id) {
		var photo = places.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
				.cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate()).body(photo.resource());
	}
}
