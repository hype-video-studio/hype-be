package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Optional;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import tools.jackson.databind.json.JsonMapper;
import java.util.UUID;

import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FlowRepository {

	public record RecentFlow(UUID id, String title, String status, Integer coverCutIndex) {}

	private final JdbcClient db;

	private final JsonMapper json;

	FlowRepository(JdbcClient db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public void insert(UUID id, String prompt, long ownerId) {
		db.sql("INSERT INTO flow (id, prompt, user_id, created_at) VALUES (?, ?, ?, CURRENT_TIMESTAMP(6))")
				.params(id.toString(), prompt, ownerId)
				.update();
	}

	public List<RecentFlow> findRecentByOwner(long ownerId, int limit, long offset) {
		return db.sql("""
				SELECT f.id,
				       LEFT(COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.script, '$.title')), ''),
				                     NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.selection, '$.title')), ''), f.prompt), 160) AS title,
				       s.status,
				       (SELECT photo.cut_number - 1
				        FROM JSON_TABLE(COALESCE(s.script, JSON_OBJECT()), '$.cuts[*]' COLUMNS (
				             cut_number FOR ORDINALITY, url VARCHAR(2048) PATH '$.photo.url')) AS photo
				        WHERE photo.url IS NOT NULL AND photo.url <> ''
				        ORDER BY photo.cut_number LIMIT 1) AS cover_cut_index
				FROM flow f
				LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.user_id = ? AND f.deleted_at IS NULL
				ORDER BY COALESCE(f.created_at, s.next_run) DESC, f.id DESC
				LIMIT ? OFFSET ?
				""").params(ownerId, limit, offset)
				.query((row, index) -> new RecentFlow(UUID.fromString(row.getString("id")),
						row.getString("title"), row.getString("status"), row.getObject("cover_cut_index", Integer.class)))
				.list();
	}

	public record Flow(String prompt, List<FlowIdeas.Idea> ideas) {}

	public Optional<Flow> findByIdAndOwner(UUID id, long ownerId) {
		return read(id, ownerId, false);
	}

	public Optional<Flow> lockForGeneration(UUID id, long ownerId) {
		try {
			return read(id, ownerId, true);
		} catch (UncategorizedSQLException error) {
			// MySQL reports NOWAIT conflicts with vendor code 3572 and generic SQLSTATE HY000.
			if (error.getSQLException().getErrorCode() == 3572) {
				throw new CannotAcquireLockException("Flow generation is already in progress", error);
			}
			throw error;
		}
	}

	private Optional<Flow> read(UUID id, long ownerId, boolean lock) {
		return db.sql("SELECT prompt, ideas FROM flow WHERE id = ? AND user_id = ? AND deleted_at IS NULL" + (lock ? " FOR UPDATE NOWAIT" : ""))
				.params(id.toString(), ownerId)
				.query((rs, row) -> {
					String stored = rs.getString("ideas");
					return new Flow(rs.getString("prompt"), stored == null ? null : json.readValue(stored, FlowIdeas.class).ideas());
				}).optional();
	}

	public void saveIdeas(UUID id, long ownerId, FlowIdeas result) {
		db.sql("UPDATE flow SET ideas = ? WHERE id = ? AND user_id = ?")
				.params(json.writeValueAsString(result), id.toString(), ownerId).update();
	}

	public boolean deleteByOwner(UUID id, long ownerId) {
		var flowId = id.toString();
		int affected = db.sql("""
				UPDATE flow SET deleted_at = CURRENT_TIMESTAMP(6)
				WHERE id = ? AND user_id = ? AND deleted_at IS NULL
				""").params(flowId, ownerId).update();
		if (affected == 1) return true;
		return db.sql("SELECT EXISTS (SELECT 1 FROM flow WHERE id = ? AND user_id = ? AND deleted_at IS NOT NULL)")
				.params(flowId, ownerId).query(Boolean.class).single();
	}
}
