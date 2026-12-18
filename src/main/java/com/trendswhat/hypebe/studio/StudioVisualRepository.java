package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class StudioVisualRepository {
	private final JdbcClient db;

	StudioVisualRepository(JdbcClient db) {
		this.db = db;
	}

	List<StudioVisual.Asset> assets(UUID flow) {
		return db.sql("SELECT id, name, kind, duration_frames FROM studio_visual_media WHERE flow_id = :flow ORDER BY created_at, id")
				.param("flow", flow.toString()).query((row, index) -> new StudioVisual.Asset(UUID.fromString(row.getString("id")),
						row.getString("name"), StudioVisual.Kind.valueOf(row.getString("kind")), row.getInt("duration_frames"))).list();
	}

	Map<UUID, StudioVisual.Asset> check(UUID flow, StudioTimeline.Arrangement edit) {
		return edit.visuals().isEmpty() ? Map.of() : StudioVisual.validateAssets(edit.visuals(), assets(flow));
	}

	@Transactional
	boolean add(UUID flow, long owner, StudioVisual.Asset asset) {
		if (db.sql("SELECT id FROM flow WHERE id = :flow AND user_id = :owner AND deleted_at IS NULL FOR UPDATE")
				.param("flow", flow.toString()).param("owner", owner).query(String.class).optional().isEmpty()) return false;
		int count = db.sql("SELECT COUNT(*) FROM studio_visual_media WHERE flow_id = :flow")
				.param("flow", flow.toString()).query(Integer.class).single();
		if (count >= StudioVisual.MAX_ASSETS) return false;
		db.sql("UPDATE flow SET edited_at = CURRENT_TIMESTAMP(6) WHERE id = ?").param(flow.toString()).update();
		return db.sql("""
				INSERT INTO studio_visual_media (flow_id, id, name, kind, duration_frames)
				VALUES (:flow, :id, :name, :kind, :duration)
				""").param("flow", flow.toString()).param("id", asset.id().toString()).param("name", asset.name())
				.param("kind", asset.kind().name()).param("duration", asset.durationFrames()).update() == 1;
	}
}
