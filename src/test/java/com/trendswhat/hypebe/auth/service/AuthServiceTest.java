package com.trendswhat.hypebe.auth.service;

import java.util.Optional;

import com.trendswhat.hypebe.auth.domain.GuestAccount;
import com.trendswhat.hypebe.auth.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthServiceTest {
	private final UserRepository users = mock(UserRepository.class);
	private final AuthService auth = new AuthService(users);

	@Test
	void guestPrincipalRetainsItsOwnNamespaceAndLeadingZeros() {
		when(users.guest("0042")).thenReturn(Optional.of(new GuestAccount("0042", "encoded")));
		var guest = auth.loadUserByUsername("0042");
		assertEquals("guest:0042", guest.getUsername());
		assertEquals("encoded", guest.getPassword());
		assertThrows(UsernameNotFoundException.class, () -> auth.loadUserByUsername("42"));
		when(users.idForSubject("guest:0042")).thenReturn(12L);
		assertEquals(12L, auth.userId(guest::getUsername));
	}

	@Test
	void onlyVerifiedEmailIsPersistedAgainstTheGoogleSubject() {
		var user = mock(OidcUser.class);
		when(user.getSubject()).thenReturn("subject");
		when(user.getEmail()).thenReturn("user@example.test");
		when(user.getEmailVerified()).thenReturn(null, false, true);
		assertThrows(OAuth2AuthenticationException.class, () -> auth.recordGoogleLogin(user));
		assertThrows(OAuth2AuthenticationException.class, () -> auth.recordGoogleLogin(user));
		verifyNoInteractions(users);
		auth.recordGoogleLogin(user);
		verify(users).recordLogin("subject", "user@example.test");
	}
}
