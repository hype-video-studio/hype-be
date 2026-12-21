package com.trendswhat.hypebe.studio;

import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class EditRequestUsage {
	// Separate from the daily idea and production allowances.
	private static final int DAILY_LIMIT = 20;
	private final JdbcClient db;

	EditRequestUsage(JdbcClient db) { this.db = db; }

	int remaining(long owner) {
		int used = db.sql("SELECT COUNT(*) FROM studio_edit_request WHERE owner_id = ? AND usage_day = UTC_DATE()")
				.param(owner).query(Integer.class).single();
		return Math.max(0, DAILY_LIMIT - used);
	}

	// Commit before calling the provider. A timeout can still be a billable request.
	@Transactional
	public void reserve(long owner, UUID requestId) {
		db.sql("SELECT id FROM users WHERE id = ? FOR UPDATE").param(owner).query(Long.class).single();
		if (remaining(owner) == 0) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			db.sql("INSERT INTO studio_edit_request (owner_id, request_id, usage_day) VALUES (?, ?, UTC_DATE())")
					.params(owner, requestId.toString()).update();
		} catch (DuplicateKeyException duplicate) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}
}
