package com.trendswhat.hypebe.studio.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.studio.service.StudioPhotoLinks;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class StudioPhotoDeliveryController {
	private final StudioPhotoLinks links;
	private final StudioQueries queries;

	StudioPhotoDeliveryController(StudioPhotoLinks links, StudioQueries queries) {
		this.links = links;
		this.queries = queries;
	}

	@GetMapping("/api/studio/references/{flow}/{key}/{expires}/{signature}.jpg")
	ResponseEntity<Resource> photo(@PathVariable UUID flow, @PathVariable String key,
			@PathVariable long expires, @PathVariable String signature) throws IOException {
		var path = links.resolve(flow, key, expires, signature);
		if (path == null || !Files.isRegularFile(path) || !queries.activeFlow(flow)) return ResponseEntity.notFound().build();
		return StudioResources.file(path, MediaType.IMAGE_JPEG);
	}
}
