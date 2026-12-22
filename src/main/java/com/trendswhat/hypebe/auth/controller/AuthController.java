package com.trendswhat.hypebe.auth.controller;

import java.security.Principal;

import com.trendswhat.hypebe.auth.dto.ProfileResponse;
import com.trendswhat.hypebe.auth.service.AuthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuthController {
	private final AuthService auth;

	AuthController(AuthService auth) {
		this.auth = auth;
	}

	@GetMapping("/api/auth/me")
	ProfileResponse me(Principal user) {
		return ProfileResponse.from(auth.profile(user));
	}
}
