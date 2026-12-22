package com.trendswhat.hypebe.studio.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos.Menu;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos.Request;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos.Status;
import com.trendswhat.hypebe.studio.service.LocalMusicService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio/audio-edit/generate")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalMusicController {
	private final AuthService auth;
	private final LocalMusicService music;

	LocalMusicController(AuthService auth, LocalMusicService music) {
		this.auth = auth;
		this.music = music;
	}

	@GetMapping
	ResponseEntity<Menu> inspect(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(music.inspect(id, auth.userId(user), csrf.getToken()));
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Status> compose(@PathVariable UUID id, Principal user, @Valid @RequestBody Request request) {
		return ResponseEntity.accepted().body(music.compose(id, auth.userId(user), request));
	}

	@GetMapping(value = "/{ticket}", produces = "audio/mpeg")
	ResponseEntity<byte[]> preview(@PathVariable UUID id, @PathVariable UUID ticket, Principal user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("audio/mpeg"))
				.body(music.preview(id, ticket, auth.userId(user)));
	}

	@PostMapping(value = "/{ticket}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
	void cancel(@PathVariable UUID id, @PathVariable UUID ticket, Principal user) {
		music.cancel(id, ticket, auth.userId(user));
	}
}
