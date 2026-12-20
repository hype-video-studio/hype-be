package com.trendswhat.hypebe.flow.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class IdeaUsage {
	// Match the existing daily storyboard allowance without using up a script slot.
	private static final int DAILY_LIMIT = 20;
	private final JdbcClient db;

	IdeaUsage(JdbcClient db) { this.db = db; }

	// If the upstream times out, the provider may already have billed this attempt.
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void reserve(long owner) {
		db.sql("""
				INSERT INTO studio_script_usage (owner_id, usage_day) VALUES (:owner, UTC_DATE())
				ON DUPLICATE KEY UPDATE idea_count = idea_count
				""").param("owner", owner).update();
		if (db.sql("""
				UPDATE studio_script_usage SET idea_count = idea_count + 1
				WHERE owner_id = :owner AND usage_day = UTC_DATE() AND idea_count < :limit
				""").param("owner", owner).param("limit", DAILY_LIMIT).update() != 1)
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
	}
}
