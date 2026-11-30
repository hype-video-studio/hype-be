package com.trendswhat.hypebe.auth.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Users {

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

	public Profile profile(String subject) {
		return db.sql("SELECT id, email, is_admin FROM users WHERE google_sub = ?")
				.param(subject)
				.query((rs, row) -> new Profile(rs.getLong("id"), rs.getString("email"), rs.getBoolean("is_admin")))
				.single();
	}

	public long idForSubject(String subject) {
		return db.sql("SELECT id FROM users WHERE google_sub = ?")
				.param(subject)
				.query(Long.class)
				.single();
	}
}
