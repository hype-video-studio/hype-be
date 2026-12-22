package com.trendswhat.hypebe.editor.repository;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Shared flow-row operations within the caller's editor transaction. */
final class EditorProjects {
	private EditorProjects() {}

	static boolean lockOwned(JdbcClient db, UUID flow, long owner) {
		return db.sql("SELECT id FROM flow WHERE id = :flow AND user_id = :owner AND deleted_at IS NULL FOR UPDATE")
				.param("flow", flow.toString()).param("owner", owner).query(String.class).optional().isPresent();
	}

	static void markEdited(JdbcClient db, UUID flow) {
		db.sql("UPDATE flow SET edited_at = CURRENT_TIMESTAMP(6) WHERE id = ?").param(flow.toString()).update();
	}
}
