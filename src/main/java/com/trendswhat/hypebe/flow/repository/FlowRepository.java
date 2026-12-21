package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Optional;
import com.trendswhat.hypebe.flow.service.FlowIdeas;
import com.trendswhat.hypebe.flow.service.PlanningThread;
import tools.jackson.databind.json.JsonMapper;
import java.util.UUID;

import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FlowRepository {

	public record RecentFlow(UUID id, String title, String status, Integer coverCutIndex, java.time.Instant modifiedAt) {
		public RecentFlow(UUID id, String title, String status, Integer coverCutIndex) {
			this(id, title, status, coverCutIndex, null);
		}
	}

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
		return projects(ownerId, limit, offset, false, "");
	}

	public List<RecentFlow> projects(long ownerId, int limit, long offset, boolean trash, String keyword) {
		return db.sql("""
				SELECT * FROM (
				SELECT f.id,
				       LEFT(COALESCE(f.display_name, NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.script, '$.title')), ''),
				                     NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.selection, '$.title')), ''), f.prompt), 160) AS title,
				       s.status, f.prompt,
				       IFNULL(f.deleted_at, GREATEST(COALESCE(f.created_at, s.next_run, '1970-01-01'),
				         COALESCE(f.edited_at,'1970-01-01'), COALESCE(s.changed_at,'1970-01-01'))) AS modified_at,
				       (SELECT photo.cut_number - 1
				        FROM JSON_TABLE(COALESCE(s.script, JSON_OBJECT()), '$.cuts[*]' COLUMNS (
				             cut_number FOR ORDINALITY, url VARCHAR(2048) PATH '$.photo.url')) AS photo
				        WHERE photo.url IS NOT NULL AND photo.url <> ''
				        ORDER BY photo.cut_number LIMIT 1) AS cover_cut_index
				FROM flow f
				LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.user_id = ? AND (f.deleted_at IS NOT NULL) = ?
				) library
				WHERE LOCATE(?, title) > 0 OR LOCATE(?, prompt) > 0
				ORDER BY modified_at DESC, id DESC
				LIMIT ? OFFSET ?
				""").params(ownerId, trash, keyword, keyword, limit, offset)
				.query((row, index) -> new RecentFlow(UUID.fromString(row.getString("id")),
						row.getString("title"), row.getString("status"), row.getObject("cover_cut_index", Integer.class), row.getTimestamp("modified_at").toInstant()))
				.list();
	}

	public boolean rename(UUID id, long owner, String name) {
		return db.sql("UPDATE flow SET display_name = ?, edited_at = CURRENT_TIMESTAMP(6) WHERE id = ? AND user_id = ? AND deleted_at IS NULL")
				.params(name, id.toString(), owner).update() == 1;
	}

	public boolean restore(UUID id, long owner) {
		return db.sql("UPDATE flow SET deleted_at = NULL, edited_at = CURRENT_TIMESTAMP(6) WHERE id = ? AND user_id = ? AND deleted_at IS NOT NULL")
				.params(id.toString(), owner).update() == 1;
	}

	public boolean revise(UUID id, long owner, String prompt, String previous) {
		return db.sql("""
				UPDATE flow SET prompt = ?, ideas = NULL, planning_thread = NULL, edited_at = CURRENT_TIMESTAMP(6)
				WHERE id = ? AND user_id = ? AND deleted_at IS NULL AND prompt = ?
				  AND NOT EXISTS (SELECT 1 FROM flow_studio s WHERE s.flow_id = flow.id)
				""").params(prompt, id.toString(), owner, previous).update() == 1;
	}

	public record Flow(String prompt, List<FlowIdeas.Idea> ideas, PlanningThread thread) {
		public Flow(String prompt, List<FlowIdeas.Idea> ideas) { this(prompt, ideas, null); }
	}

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
		return db.sql("SELECT prompt, ideas, planning_thread FROM flow WHERE id = ? AND user_id = ? AND deleted_at IS NULL" + (lock ? " FOR UPDATE NOWAIT" : ""))
				.params(id.toString(), ownerId)
				.query((rs, row) -> {
					String stored = rs.getString("ideas");
					String thread = rs.getString("planning_thread");
					return new Flow(rs.getString("prompt"), stored == null ? null : json.readValue(stored, FlowIdeas.class).ideas(),
							thread == null ? null : json.readValue(thread, PlanningThread.class));
				}).optional();
	}

	public boolean hasStudio(UUID id) {
		return db.sql("SELECT EXISTS (SELECT 1 FROM flow_studio WHERE flow_id = ?)")
				.param(id.toString()).query(Boolean.class).single();
	}

	public void saveThread(UUID id, long owner, String prompt, FlowIdeas ideas, PlanningThread thread) {
		db.sql("""
				UPDATE flow SET prompt = ?, ideas = ?, planning_thread = ?, edited_at = CURRENT_TIMESTAMP(6)
				WHERE id = ? AND user_id = ? AND deleted_at IS NULL
				""").params(prompt, ideas == null ? null : json.writeValueAsString(ideas), json.writeValueAsString(thread), id.toString(), owner).update();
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
