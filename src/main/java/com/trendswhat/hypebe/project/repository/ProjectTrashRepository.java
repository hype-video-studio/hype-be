package com.trendswhat.hypebe.project.repository;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.project.domain.TrashSnapshot;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ProjectTrashRepository {
	private static final String BUSY = """
			(COALESCE(s.status IN ('SCRIPT_PENDING','VIDEO_PENDING','VIDEO_UNCERTAIN'), FALSE)
			 OR COALESCE(f.planning_until > CURRENT_TIMESTAMP(6), FALSE)
			 OR s.production_due IS NOT NULL
			 OR COALESCE(s.lease_until > CURRENT_TIMESTAMP(6), FALSE)
			 OR EXISTS (SELECT 1 FROM studio_external_video v WHERE v.source_id = f.id
			            AND v.phase NOT IN ('COMPLETE','FAILED','CLOSED')))
			""";

	private final JdbcClient db;
	private final JsonMapper json;

	public ProjectTrashRepository(JdbcClient db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	public boolean moveBatch(long owner, List<String> batch) {
		var eligible = db.sql("""
				SELECT f.id FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.user_id = :owner AND f.deleted_at IS NULL AND f.id IN (:ids) AND NOT
				""" + BUSY + " FOR UPDATE").param("owner", owner).param("ids", batch).query(String.class).list();
		// Stale, busy and foreign selections all roll back the entire operation.
		if (eligible.size() != batch.size()) return false;
		int moved = db.sql("""
				UPDATE flow SET deleted_at = CURRENT_TIMESTAMP(6)
				WHERE user_id = :owner AND deleted_at IS NULL AND id IN (:ids)
				""").param("owner", owner).param("ids", eligible).update();
		db.sql("UPDATE users SET pending_video = NULL WHERE id = :owner AND pending_video IN (:ids)")
				.param("owner", owner).param("ids", eligible).update();
		return moved == eligible.size();
	}

	public TrashSnapshot read(long owner, boolean lock) {
		var rows = db.sql("""
				SELECT f.id, f.deleted_at,
				       LEFT(COALESCE(f.display_name, NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.script, '$.title')), ''),
				            NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.selection, '$.title')), ''), f.prompt), 160) AS title,
				""" + BUSY + """
				AS busy FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.user_id = :owner AND f.deleted_at IS NOT NULL
				ORDER BY f.deleted_at DESC, f.id DESC
				""" + (lock ? " FOR UPDATE" : "")).param("owner", owner)
				.query((rs, row) -> new TrashSnapshot.Entry(UUID.fromString(rs.getString("id")), rs.getString("title"),
						rs.getTimestamp("deleted_at").toInstant(), rs.getBoolean("busy"))).list();
		return new TrashSnapshot(rows, Studio.digest(json.writeValueAsBytes(rows)));
	}

	public boolean deleteBatch(long owner, List<String> batch) {
		// Only the IDs just locked for this owner can enter a child-table delete.
		db.sql("DELETE FROM studio_external_video WHERE source_id IN (:ids)").param("ids", batch).update();
		for (var table : List.of("studio_export_history", "studio_picture_timeline", "studio_visual_media",
				"studio_audio_edit", "studio_audio_media", "studio_video_version", "flow_studio")) {
			db.sql("DELETE FROM " + table + " WHERE flow_id IN (:ids)").param("ids", batch).update();
		}
		int removed = db.sql("DELETE FROM flow WHERE user_id = :owner AND deleted_at IS NOT NULL AND id IN (:ids)")
				.param("owner", owner).param("ids", batch).update();
		return removed == batch.size();
	}
}
