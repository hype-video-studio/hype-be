package com.trendswhat.hypebe.generation.controller;

import java.security.Principal;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.generation.service.VideoQuotaService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class VideoQuotaController {
	private final VideoQuotaService quota;
	private final AuthService auth;

	public VideoQuotaController(VideoQuotaService quota, AuthService auth) {
		this.quota = quota;
		this.auth = auth;
	}

	@GetMapping("/api/flows/video-quota")
	ResponseEntity<VideoQuotaService.Status> status(Principal user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(quota.status(auth.userId(user)));
	}
}
