package com.trendswhat.hypebe.studio;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
class ProjectTrash {
	record Entry(UUID id, String title, Instant deletedAt, boolean busy) {}
	record Preview(List<Entry> items, String revision) {}

	private static final String BUSY = """
			(COALESCE(s.status IN ('SCRIPT_PENDING','VIDEO_PENDING','VIDEO_UNCERTAIN'), FALSE)
			 OR s.production_due IS NOT NULL
			 OR COALESCE(s.lease_until > CURRENT_TIMESTAMP(6), FALSE)
			 OR EXISTS (SELECT 1 FROM studio_external_video v WHERE v.source_id = f.id
			            AND v.phase NOT IN ('COMPLETE','FAILED','CLOSED')))
			""";

	private final JdbcClient db;
	private final JsonMapper json;

	ProjectTrash(JdbcClient db, JsonMapper json) {
		this.db = db;
		this.json = json;
	}

	@Transactional
	public void move(long owner, List<UUID> selected) {
		if (selected.isEmpty() || new HashSet<>(selected).size() != selected.size())
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		for (var batch : batches(selected)) {
			var eligible = db.sql("""
					SELECT f.id FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
					WHERE f.user_id = :owner AND f.deleted_at IS NULL AND f.id IN (:ids) AND NOT
					""" + BUSY + " FOR UPDATE").param("owner", owner).param("ids", batch).query(String.class).list();
			// Stale, busy and foreign selections all roll back the entire operation.
			if (eligible.size() != batch.size()) throw new ResponseStatusException(HttpStatus.CONFLICT);
			int moved = db.sql("""
					UPDATE flow SET deleted_at = CURRENT_TIMESTAMP(6)
					WHERE user_id = :owner AND deleted_at IS NULL AND id IN (:ids)
					""").param("owner", owner).param("ids", eligible).update();
			if (moved != eligible.size()) throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
	}

	@Transactional(readOnly = true)
	public Preview preview(long owner) {
		return read(owner, false);
	}

	private Preview read(long owner, boolean lock) {
		var rows = db.sql("""
				SELECT f.id, f.deleted_at,
				       LEFT(COALESCE(f.display_name, NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.script, '$.title')), ''),
				            NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.selection, '$.title')), ''), f.prompt), 160) AS title,
				""" + BUSY + """
				AS busy FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.user_id = :owner AND f.deleted_at IS NOT NULL
				ORDER BY f.deleted_at DESC, f.id DESC
				""" + (lock ? " FOR UPDATE" : "")).param("owner", owner)
				.query((rs, row) -> new Entry(UUID.fromString(rs.getString("id")), rs.getString("title"),
						rs.getTimestamp("deleted_at").toInstant(), rs.getBoolean("busy"))).list();
		return new Preview(rows, Studio.digest(json.writeValueAsBytes(rows)));
	}

	@Transactional
	public List<UUID> empty(long owner, String revision) {
		// The user confirms one exact snapshot, never a page or a search result.
		var current = read(owner, true);
		if (current.items().isEmpty() || !current.revision().equals(revision) || current.items().stream().anyMatch(Entry::busy))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		var ids = current.items().stream().map(Entry::id).toList();
		for (var batch : batches(ids)) {
			// Only the IDs just locked for this owner can enter a child-table delete.
			db.sql("DELETE FROM studio_external_video WHERE source_id IN (:ids)").param("ids", batch).update();
			for (var table : List.of("studio_export_history", "studio_picture_timeline", "studio_visual_media",
					"studio_audio_edit", "studio_audio_media", "studio_video_version", "flow_studio")) {
				db.sql("DELETE FROM " + table + " WHERE flow_id IN (:ids)").param("ids", batch).update();
			}
			int removed = db.sql("DELETE FROM flow WHERE user_id = :owner AND deleted_at IS NOT NULL AND id IN (:ids)")
					.param("owner", owner).param("ids", batch).update();
			if (removed != batch.size()) throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return ids;
	}

	private static List<List<String>> batches(List<UUID> ids) {
		return ids.stream().map(UUID::toString).sorted().gather(java.util.stream.Gatherers.windowFixed(256)).toList();
	}
}
