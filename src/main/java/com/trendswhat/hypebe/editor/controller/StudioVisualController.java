package com.trendswhat.hypebe.editor.controller;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.service.StudioVisualService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio/timeline/media")
class StudioVisualController {
	private final AuthService auth;
	private final StudioVisualService visuals;

	StudioVisualController(AuthService auth, StudioVisualService visuals) {
		this.auth = auth;
		this.visuals = visuals;
	}

	@GetMapping
	List<StudioVisual.Asset> assets(@PathVariable UUID id, Principal user) {
		return visuals.assets(id, auth.userId(user));
	}

	@PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	ResponseEntity<StudioVisual.Asset> upload(@PathVariable UUID id, @RequestParam String name,
			Principal user, HttpServletRequest request) {
		var asset = visuals.upload(id, name, auth.userId(user), request.getContentLengthLong(), request::getInputStream);
		return ResponseEntity.status(HttpStatus.CREATED).body(asset);
	}

	@GetMapping("/{media}/content")
	ResponseEntity<Resource> content(@PathVariable UUID id, @PathVariable UUID media, Principal user) {
		var content = visuals.media(id, media, auth.userId(user), false);
		return StudioResources.file(content.path(), content.photo() ? MediaType.IMAGE_PNG : StudioResources.MP4);
	}

	@GetMapping("/{media}/thumbnail")
	ResponseEntity<Resource> thumbnail(@PathVariable UUID id, @PathVariable UUID media, Principal user) {
		var thumbnail = visuals.media(id, media, auth.userId(user), true);
		return StudioResources.file(thumbnail.path(), thumbnail.photo() ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG);
	}
}
