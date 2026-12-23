package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class StudioVisualRepository {
	private final StudioVisualMapper db;

	StudioVisualRepository(StudioVisualMapper db) {
		this.db = db;
	}

	public List<StudioVisual.Asset> assets(UUID flow) {
		return db.assets(flow.toString()).stream()
				.map(row -> new StudioVisual.Asset(UUID.fromString(row.id()),
						row.name(), StudioVisual.Kind.valueOf(row.kind()), row.durationFrames())).toList();
	}

	public Map<UUID, StudioVisual.Asset> check(UUID flow, StudioTimeline.Arrangement edit) {
		return edit.visuals().isEmpty() ? Map.of() : StudioVisual.validateAssets(edit.visuals(), assets(flow));
	}

	@Transactional
	public boolean add(UUID flow, long owner, StudioVisual.Asset asset) {
		if (db.lockOwned(flow.toString(), owner).isEmpty()) return false;
		int count = db.countAssets(flow.toString());
		if (count >= StudioVisual.MAX_ASSETS) return false;
		db.markEdited(flow.toString());
		return db.add(flow.toString(), asset.id().toString(), asset.name(), asset.kind().name(), asset.durationFrames()) == 1;
	}
}
