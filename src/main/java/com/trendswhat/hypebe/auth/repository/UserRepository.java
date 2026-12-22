package com.trendswhat.hypebe.auth.repository;

import java.util.Optional;

import com.trendswhat.hypebe.auth.domain.GuestAccount;
import com.trendswhat.hypebe.auth.domain.UserProfile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {
	private final JdbcClient db;

	UserRepository(JdbcClient db) {
		this.db = db;
	}

	public void recordLogin(String subject, String email) {
		db.sql("""
				INSERT INTO users (google_sub, email) VALUES (:subject, :email)
				ON DUPLICATE KEY UPDATE email = :email
				""")
				.param("subject", subject)
				.param("email", email)
				.update();
	}

	public Optional<GuestAccount> guest(String number) {
		return db.sql("SELECT guest_number, guest_password_hash FROM users WHERE guest_number = ?")
				.param(number)
				.query((rs, row) -> new GuestAccount(rs.getString(1), rs.getString(2)))
				.optional();
	}

	private JdbcClient.StatementSpec bySubject(String select, String subject) {
		if (subject.startsWith(GuestAccount.PREFIX)) {
			return db.sql(select + " WHERE guest_number = ?").param(subject.substring(GuestAccount.PREFIX.length()));
		}
		return db.sql(select + " WHERE google_sub = ?").param(subject);
	}

	public UserProfile profile(String subject) {
		return bySubject("SELECT id, email, is_admin FROM users", subject)
				.query((rs, row) -> new UserProfile(rs.getLong("id"), rs.getString("email"), rs.getBoolean("is_admin")))
				.single();
	}

	public long idForSubject(String subject) {
		return bySubject("SELECT id FROM users", subject).query(Long.class).single();
	}
}
