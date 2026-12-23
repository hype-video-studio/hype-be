package com.trendswhat.hypebe.youtube.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Session;
import com.trendswhat.hypebe.youtube.domain.YouTubeChannel.Progress;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Approval;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Channel;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Request;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Suggestion;
import com.trendswhat.hypebe.youtube.dto.YouTubeDtos.Uploaded;
import com.trendswhat.hypebe.youtube.service.YouTubeService;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class YouTubeController {
	private static final String STATE = "youtube.oauth.state";
	private final AuthService users;
	private final YouTubeService youtube;

	YouTubeController(AuthService users, YouTubeService youtube) {
		this.users = users;
		this.youtube = youtube;
	}

	private Session key(Principal user, HttpSession session) {
		return new Session(users.userId(user), session.getId());
	}

	@GetMapping("/api/youtube/connect")
	ResponseEntity<Void> connect(HttpSession session) {
		var state = UUID.randomUUID().toString();
		session.setAttribute(STATE, state);
		return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
				.location(youtube.authorize(state)).build();
	}

	@GetMapping(value = "/api/youtube/callback", produces = "text/html;charset=UTF-8")
	ResponseEntity<String> callback(Principal user, HttpSession session, @RequestParam(required = false) String state,
			@RequestParam(required = false) String code) {
		boolean connected = false;
		if (state != null && state.equals(session.getAttribute(STATE))) {
			session.removeAttribute(STATE);
			if (code != null && !code.isBlank()) {
				try {
					youtube.connect(key(user, session), code);
					connected = true;
				} catch (RuntimeException ignored) {
					// Don't expose Google credentials or provider responses to the popup.
				}
			}
		}
		var message = connected ? "YouTube 채널을 연결했어요." : "YouTube 채널을 연결하지 못했어요. 권한을 확인하고 다시 시도해 주세요.";
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy", "no-referrer")
				.body("<!doctype html><meta charset=utf-8><title>YouTube</title><p>" + message
						+ " 이 창을 닫아 주세요.</p><script>window.close()</script>");
	}

	@GetMapping("/api/youtube/channel")
	ResponseEntity<Channel> channel(Principal user, HttpSession session, CsrfToken csrf) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new Channel(youtube.channel(key(user, session)), csrf.getToken()));
	}

	@PostMapping(value = "/api/flows/{id}/studio/youtube/proposal", consumes = MediaType.APPLICATION_JSON_VALUE)
	Suggestion propose(@PathVariable UUID id, Principal user, HttpSession session, @Valid @RequestBody Request request) {
		return youtube.propose(key(user, session), id, request);
	}

	@PostMapping(value = "/api/flows/{id}/studio/youtube/upload", consumes = MediaType.APPLICATION_JSON_VALUE)
	Uploaded upload(@PathVariable UUID id, Principal user, HttpSession session, @Valid @RequestBody Approval approval) {
		return youtube.upload(key(user, session), id, approval);
	}

	@GetMapping("/api/youtube/uploads/{proposalId}")
	ResponseEntity<Progress> progress(@PathVariable UUID proposalId, Principal user, HttpSession session) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(youtube.progress(key(user, session), proposalId));
	}

	@ExceptionHandler(YouTubeService.UploadFailure.class)
	ResponseEntity<java.util.Map<String, String>> uploadFailure(YouTubeService.UploadFailure failure) {
		return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(java.util.Map.of("code", failure.getMessage()));
	}

	@ExceptionHandler(YouTubeService.Reconnect.class)
	@ResponseStatus(HttpStatus.FORBIDDEN)
	void reconnect() {}
}
