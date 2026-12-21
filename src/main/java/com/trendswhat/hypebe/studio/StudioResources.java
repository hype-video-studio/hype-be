package com.trendswhat.hypebe.studio;

import java.nio.file.Files;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

final class StudioResources {
	private StudioResources() {}

	static ResponseEntity<Resource> file(java.nio.file.Path path, MediaType type) {
		if (!Files.isRegularFile(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).body(new FileSystemResource(path));
	}
}
