package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class StudioVisualRepository {
	private final JdbcClient db;

	StudioVisualRepository(JdbcClient db) {
		this.db = db;
	}

	public List<StudioVisual.Asset> assets(UUID flow) {
		return db.sql("SELECT id, name, kind, duration_frames FROM studio_visual_media WHERE flow_id = :flow ORDER BY created_at, id")
				.param("flow", flow.toString()).query((row, index) -> new StudioVisual.Asset(UUID.fromString(row.getString("id")),
						row.getString("name"), StudioVisual.Kind.valueOf(row.getString("kind")), row.getInt("duration_frames"))).list();
	}

	public Map<UUID, StudioVisual.Asset> check(UUID flow, StudioTimeline.Arrangement edit) {
		return edit.visuals().isEmpty() ? Map.of() : StudioVisual.validateAssets(edit.visuals(), assets(flow));
	}

	@Transactional
	public boolean add(UUID flow, long owner, StudioVisual.Asset asset) {
		if (!EditorProjects.lockOwned(db, flow, owner)) return false;
		int count = db.sql("SELECT COUNT(*) FROM studio_visual_media WHERE flow_id = :flow")
				.param("flow", flow.toString()).query(Integer.class).single();
		if (count >= StudioVisual.MAX_ASSETS) return false;
		EditorProjects.markEdited(db, flow);
		return db.sql("""
				INSERT INTO studio_visual_media (flow_id, id, name, kind, duration_frames)
				VALUES (:flow, :id, :name, :kind, :duration)
				""").param("flow", flow.toString()).param("id", asset.id().toString()).param("name", asset.name())
				.param("kind", asset.kind().name()).param("duration", asset.durationFrames()).update() == 1;
	}
}
