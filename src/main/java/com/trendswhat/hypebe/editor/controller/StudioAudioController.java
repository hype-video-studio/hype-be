package com.trendswhat.hypebe.editor.controller;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.dto.EditorDtos.AudioView;
import com.trendswhat.hypebe.editor.service.StudioAudioService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio/audio-edit")
class StudioAudioController {
	private final AuthService auth;
	private final StudioAudioService audio;

	StudioAudioController(AuthService auth, StudioAudioService audio) {
		this.auth = auth;
		this.audio = audio;
	}

	@GetMapping
	AudioView view(@PathVariable UUID id, Principal user) {
		return audio.view(id, auth.userId(user));
	}

	@PostMapping(value = "/media", consumes = {MediaType.APPLICATION_OCTET_STREAM_VALUE, "audio/mpeg", "audio/wav"})
	ResponseEntity<StudioAudio.Media> upload(@PathVariable UUID id, @RequestParam String name,
			Principal user, HttpServletRequest request) {
		var media = audio.upload(id, name, auth.userId(user), request.getContentLengthLong(), request::getInputStream);
		return ResponseEntity.status(HttpStatus.CREATED).body(media);
	}

	@GetMapping("/media/{media}")
	ResponseEntity<Resource> media(@PathVariable UUID id, @PathVariable UUID media, Principal user) {
		return StudioResources.file(audio.media(id, media, auth.userId(user)), MediaType.parseMediaType("audio/wav"));
	}

	@GetMapping("/media/{media}/waveform")
	List<Integer> waveform(@PathVariable UUID id, @PathVariable UUID media, Principal user) {
		return audio.waveform(id, media, auth.userId(user));
	}

	@PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioAudio.Arrangement save(@PathVariable UUID id, Principal user,
			@Valid @RequestBody StudioAudio.Arrangement edit) {
		return audio.save(id, auth.userId(user), edit);
	}
}
