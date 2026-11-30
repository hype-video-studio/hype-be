package com.trendswhat.hypebe.auth.controller;

import com.trendswhat.hypebe.auth.repository.Users;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuthController {

	private final Users users;

	AuthController(Users users) {
		this.users = users;
	}

	@GetMapping("/api/auth/me")
	Users.Profile me(@AuthenticationPrincipal OidcUser user) {
		return users.profile(user.getSubject());
	}
}
