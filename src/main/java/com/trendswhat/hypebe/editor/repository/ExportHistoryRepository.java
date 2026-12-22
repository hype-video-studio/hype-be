package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot.Entry;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ExportHistoryRepository {
	private final JdbcClient db;
	private final ObjectMapper json;

	public ExportHistoryRepository(JdbcClient db, ObjectMapper json) {
		this.db = db;
		this.json = json;
	}

	public String remember(UUID flow, long owner, ExportSnapshot snapshot) {
		var bytes = json.writeValueAsBytes(snapshot);
		String id = Studio.digest(bytes);
		db.sql("""
				INSERT INTO studio_export_history (flow_id,id,snapshot)
				SELECT id,:id,:data FROM flow WHERE id=:flow AND user_id=:owner AND deleted_at IS NULL
				ON DUPLICATE KEY UPDATE saved_at=CURRENT_TIMESTAMP(6)
				""").param("flow", flow.toString()).param("owner", owner).param("id", id)
				.param("data", new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).update();
		return id;
	}

	public List<Entry> list(UUID flow, int limit, int offset) {
		return db.sql("""
				SELECT id, UNIX_TIMESTAMP(saved_at)*1000 AS stamp, snapshot
				FROM studio_export_history WHERE flow_id=? ORDER BY saved_at DESC, id DESC LIMIT ? OFFSET ?
				""").params(flow.toString(), limit, offset).query((row, index) -> {
					var state = json.readValue(row.getString("snapshot"), ExportSnapshot.class);
					return new Entry(row.getString("id"), state.video(), row.getLong("stamp"), state.timeline().clips().size(),
							(int) state.audio().clips().stream().filter(c -> !c.muted() && c.volume() > 0).count(),
							state.captions(), state.burned(), EditorResolution.orHD(state.resolution()));
				}).list();
	}

	public Optional<ExportSnapshot> load(UUID flow, long owner, String id) {
		return db.sql("""
				SELECT h.snapshot FROM studio_export_history h JOIN flow f ON f.id=h.flow_id
				WHERE h.flow_id=? AND h.id=? AND f.user_id=? AND f.deleted_at IS NULL
				""").params(flow.toString(), id, owner)
				.query((row, index) -> json.readValue(row.getString("snapshot"), ExportSnapshot.class))
				.optional();
	}
}
