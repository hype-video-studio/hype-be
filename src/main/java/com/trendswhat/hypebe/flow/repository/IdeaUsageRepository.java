package com.trendswhat.hypebe.flow.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class IdeaUsageRepository {
	private final JdbcClient db;

	public IdeaUsageRepository(JdbcClient db) {
		this.db = db;
	}

	public boolean reserve(long owner, int limit) {
		db.sql("""
				INSERT INTO studio_script_usage (owner_id, usage_day) VALUES (:owner, UTC_DATE())
				ON DUPLICATE KEY UPDATE idea_count = idea_count
				""").param("owner", owner).update();
		return db.sql("""
				UPDATE studio_script_usage SET idea_count = idea_count + 1
				WHERE owner_id = :owner AND usage_day = UTC_DATE() AND idea_count < :limit
				""").param("owner", owner).param("limit", limit).update() == 1;
	}
}
