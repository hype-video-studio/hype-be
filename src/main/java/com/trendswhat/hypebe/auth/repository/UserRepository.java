package com.trendswhat.hypebe.auth.repository;

import java.util.Optional;

import com.trendswhat.hypebe.auth.domain.GuestAccount;
import com.trendswhat.hypebe.auth.domain.UserProfile;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {
	private final UserMapper users;

	UserRepository(UserMapper users) {
		this.users = users;
	}

	public void recordLogin(String subject, String email) {
		users.recordLogin(subject, email);
	}

	public Optional<GuestAccount> guest(String number) {
		return users.guest(number);
	}

	public UserProfile profile(String subject) {
		var profile = subject.startsWith(GuestAccount.PREFIX)
				? users.byGuest(subject.substring(GuestAccount.PREFIX.length()))
				: users.byGoogle(subject);
		return profile.orElseThrow(() -> new EmptyResultDataAccessException(1));
	}

	public long idForSubject(String subject) {
		return profile(subject).id();
	}
}
