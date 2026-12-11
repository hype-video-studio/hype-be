package com.trendswhat.hypebe.auth.controller;

import com.trendswhat.hypebe.auth.repository.Users;

import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuthController {

	private final Users users;

	AuthController(Users users) {
		this.users = users;
	}

	@GetMapping("/api/auth/me")
	Users.Profile me(Principal user) {
		return users.profile(user.getName());
	}
}
