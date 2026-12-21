package com.trendswhat.hypebe.auth.repository;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Users {

	public record Guest(String number, String passwordHash) {}

	public record Profile(long id, String email, boolean isAdmin) {}

	private final JdbcClient db;

	Users(JdbcClient db) {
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

	public Optional<Guest> guest(String number) {
		return db.sql("SELECT guest_number, guest_password_hash FROM users WHERE guest_number = ?")
				.param(number)
				.query((rs, row) -> new Guest(rs.getString(1), rs.getString(2)))
				.optional();
	}

	private JdbcClient.StatementSpec bySubject(String select, String subject) {
		if (subject.startsWith("guest:")) {
			return db.sql(select + " WHERE guest_number = ?").param(subject.substring("guest:".length()));
		}
		return db.sql(select + " WHERE google_sub = ?").param(subject);
	}

	public Profile profile(String subject) {
		return bySubject("SELECT id, email, is_admin FROM users", subject)
				.query((rs, row) -> new Profile(rs.getLong("id"), rs.getString("email"), rs.getBoolean("is_admin")))
				.single();
	}

	public long idForSubject(String subject) {
		return bySubject("SELECT id FROM users", subject).query(Long.class).single();
	}
}
