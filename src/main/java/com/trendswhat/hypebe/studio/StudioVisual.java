package com.trendswhat.hypebe.studio;

import static com.trendswhat.hypebe.studio.StudioAudio.TOTAL_FRAMES;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

final class StudioVisual {
	static final int MAX_ASSETS = 12;
	static final int MAX_PLACEMENTS = 8;
	static final long MAX_VIDEO_BYTES = 60_000_000;
	enum Kind { PHOTO, VIDEO }
	enum Layer { REPLACEMENT, OVERLAY }
	record Asset(UUID id, String name, Kind kind, int durationFrames) {}
	record Placement(@NotNull UUID id, @NotNull UUID assetId, @NotNull Layer layer,
			@Min(0) @Max(TOTAL_FRAMES - 1) int startFrame,
			@Min(0) @Max(TOTAL_FRAMES - 1) int sourceInFrame,
			@Min(1) @Max(TOTAL_FRAMES) int durationFrames) {
		int endFrame() { return startFrame + durationFrames; }
	}

	static List<Placement> normalize(List<Placement> placements) {
		if (placements == null) return List.of();
		if (placements.size() > MAX_PLACEMENTS) throw new IllegalArgumentException("Too many visual items");
		var sorted = placements.stream().sorted(Comparator.comparing(Placement::layer)
				.thenComparingInt(Placement::startFrame)).toList();
		var ends = new EnumMap<Layer, Integer>(Layer.class);
		var ids = new HashSet<UUID>();
		for (var item : sorted) {
			if (!ids.add(item.id()) || item.sourceInFrame() < 0 || item.durationFrames() < 1
					|| item.startFrame() < ends.getOrDefault(item.layer(), 0)
					|| item.endFrame() > TOTAL_FRAMES) throw new IllegalArgumentException("Invalid visual placement");
			ends.put(item.layer(), item.endFrame());
		}
		return sorted;
	}

	static HashMap<UUID, Asset> validateAssets(List<Placement> placements, List<Asset> assets) {
		var byId = new HashMap<UUID, Asset>();
		for (var asset : assets) byId.put(asset.id(), asset);
		for (var item : placements) {
			var asset = byId.get(item.assetId());
			if (asset == null || (asset.kind() == Kind.PHOTO && item.sourceInFrame() != 0)
					|| item.sourceInFrame() + item.durationFrames() > asset.durationFrames()) {
				throw new IllegalArgumentException("Visual media is unavailable or too short");
			}
		}
		return byId;
	}
}
