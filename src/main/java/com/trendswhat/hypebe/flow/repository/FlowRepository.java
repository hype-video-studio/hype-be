package com.trendswhat.hypebe.flow.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FlowRepository {

	private final JdbcClient db;

	FlowRepository(JdbcClient db) {
		this.db = db;
	}

	public void insert(UUID id, String prompt, long ownerId) {
		db.sql("INSERT INTO flow (id, prompt, user_id) VALUES (?, ?, ?)")
				.params(id.toString(), prompt, ownerId)
				.update();
	}

	public Optional<String> findPromptByIdAndOwner(UUID id, long ownerId) {
		return db.sql("SELECT prompt FROM flow WHERE id = ? AND user_id = ?")
				.params(id.toString(), ownerId)
				.query(String.class)
				.optional();
	}
}
