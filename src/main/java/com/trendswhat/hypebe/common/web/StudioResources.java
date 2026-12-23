package com.trendswhat.hypebe.common.web;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

public final class StudioResources {
	public static final MediaType MP4 = MediaType.parseMediaType("video/mp4");
	public static final MediaType VTT = MediaType.parseMediaType("text/vtt;charset=UTF-8");

	private StudioResources() {}

	public static ResponseEntity<Resource> file(Path path, MediaType type) {
		return file(path, type, null);
	}

	public static ResponseEntity<Resource> file(Path path, MediaType type, String disposition) {
		if (!Files.isRegularFile(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var response = ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type);
		if (disposition != null) response.header(HttpHeaders.CONTENT_DISPOSITION, disposition);
		return response.body(new FileSystemResource(path));
	}
}
