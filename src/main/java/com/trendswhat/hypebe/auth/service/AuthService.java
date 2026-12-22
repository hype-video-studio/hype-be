package com.trendswhat.hypebe.auth.service;

import java.security.Principal;

import com.trendswhat.hypebe.auth.domain.UserProfile;
import com.trendswhat.hypebe.auth.repository.UserRepository;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

@Service
public class AuthService implements UserDetailsService {
	private final UserRepository users;

	public AuthService(UserRepository users) {
		this.users = users;
	}

	@Override
	public UserDetails loadUserByUsername(String number) {
		var guest = users.guest(number).orElseThrow(() -> new UsernameNotFoundException("Unknown guest"));
		return User.withUsername(guest.subject()).password(guest.passwordHash()).roles("GUEST").build();
	}

	public void recordGoogleLogin(OidcUser user) {
		if (user.getEmail() == null || !Boolean.TRUE.equals(user.getEmailVerified())) {
			throw new OAuth2AuthenticationException(new OAuth2Error("unverified_email"));
		}
		users.recordLogin(user.getSubject(), user.getEmail());
	}

	public long userId(Principal principal) {
		return users.idForSubject(principal.getName());
	}

	public UserProfile profile(Principal principal) {
		return users.profile(principal.getName());
	}
}
