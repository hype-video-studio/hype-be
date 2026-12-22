package com.trendswhat.hypebe.generation.controller;

import java.io.IOException;
import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.FramingRequest;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Plan;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Request;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Result;
import com.trendswhat.hypebe.generation.service.DepthVideoService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Entirely local. The browser sends a bounded inverse-depth grid, never an executable model, URL or file path. */
@RestController
@RequestMapping("/api/flows/{id}/studio/motion")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class DepthVideoController {
	private final AuthService auth;
	private final DepthVideoService depth;

	DepthVideoController(AuthService auth, DepthVideoService depth) {
		this.auth = auth;
		this.depth = depth;
	}

	@GetMapping
	Plan info(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		return depth.info(id, auth.userId(user), csrf.getToken());
	}

	@PostMapping(value = "/preview", consumes = MediaType.APPLICATION_JSON_VALUE, produces = "video/mp4")
	byte[] preview(@PathVariable UUID id, Principal user, @RequestBody Request body)
			throws IOException, InterruptedException {
		return depth.preview(id, auth.userId(user), body);
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	Result create(@PathVariable UUID id, Principal user, @RequestBody Request body) {
		return depth.create(id, auth.userId(user), body);
	}

	@PostMapping(value = "/framing", consumes = MediaType.APPLICATION_JSON_VALUE)
	Result frame(@PathVariable UUID id, Principal user, @RequestBody FramingRequest body) {
		return depth.frame(id, auth.userId(user), body);
	}
}
