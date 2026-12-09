package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class StudioPhotoDeliveryController {
	private final StudioPhotoLinks links;
	private final StudioRepository jobs;

	StudioPhotoDeliveryController(StudioPhotoLinks links, StudioRepository jobs) {
		this.links = links;
		this.jobs = jobs;
	}

	@GetMapping("/api/studio/references/{flow}/{key}/{expires}/{signature}.jpg")
	ResponseEntity<Resource> photo(@PathVariable UUID flow, @PathVariable String key,
			@PathVariable long expires, @PathVariable String signature) throws IOException {
		var path = links.resolve(flow, key, expires, signature);
		if (path == null || !Files.isRegularFile(path) || !jobs.activeFlow(flow)) return ResponseEntity.notFound().build();
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.contentType(MediaType.IMAGE_JPEG).body(new FileSystemResource(path));
	}
}
