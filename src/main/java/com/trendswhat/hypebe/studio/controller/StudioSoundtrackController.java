package com.trendswhat.hypebe.studio.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.service.StudioSoundtrackService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio")
class StudioSoundtrackController {
	private final AuthService auth;
	private final StudioSoundtrackService tracks;

	StudioSoundtrackController(AuthService auth, StudioSoundtrackService tracks) {
		this.auth = auth;
		this.tracks = tracks;
	}

	@PutMapping(value = "/audio", consumes = {"audio/mpeg", MediaType.APPLICATION_OCTET_STREAM_VALUE})
	StudioDtos.View uploadAudio(@PathVariable UUID id, Principal user, HttpServletRequest request) {
		return tracks.uploadAudio(id, auth.userId(user), request.getContentLengthLong(), request::getInputStream);
	}

	@DeleteMapping("/audio")
	StudioDtos.View removeAudio(@PathVariable UUID id, Principal user) {
		return tracks.removeAudio(id, auth.userId(user));
	}

	@GetMapping("/audio")
	ResponseEntity<Resource> uploadedAudio(@PathVariable UUID id, Principal user) {
		return StudioResources.file(tracks.uploadedAudio(id, auth.userId(user)), MediaType.parseMediaType("audio/mpeg"));
	}

	@PostMapping(value = "/audio/silent", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioDtos.View muteAudio(@PathVariable UUID id, Principal user) {
		return tracks.muteAudio(id, auth.userId(user));
	}
}
