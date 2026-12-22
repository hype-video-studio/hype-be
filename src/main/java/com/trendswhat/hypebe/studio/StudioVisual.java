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
	enum Corner {
		TOP_LEFT(false, false), TOP_RIGHT(true, false), BOTTOM_LEFT(false, true), BOTTOM_RIGHT(true, true);
		final boolean right, bottom;
		Corner(boolean right, boolean bottom) { this.right = right; this.bottom = bottom; }
	}
	enum Size {
		SMALL(180, 250), MEDIUM(260, 360), LARGE(360, 496);
		final int width, height;
		Size(int width, int height) { this.width = width; this.height = height; }
	}
	record Asset(UUID id, String name, Kind kind, int durationFrames) {}
	record Placement(@NotNull UUID id, @NotNull UUID assetId, @NotNull Layer layer,
			@Min(0) @Max(StudioTimeline.MAX_EDIT_FRAMES - 1) int startFrame,
			@Min(0) @Max(TOTAL_FRAMES - 1) int sourceInFrame,
			@Min(1) @Max(TOTAL_FRAMES) int durationFrames,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Corner corner,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Size size) {
		Placement(UUID id, UUID assetId, Layer layer, int startFrame, int sourceInFrame, int durationFrames) {
			this(id, assetId, layer, startFrame, sourceInFrame, durationFrames, null, null);
		}
		Size bounds() { return size == null ? Size.MEDIUM : size; }
		String position() { return position(EditorResolution.HD); }
		String position(EditorResolution grid) {
			if (layer == Layer.REPLACEMENT) return "x=0:y=0";
			// Unpositioned projects retain their historical upper right alignment.
			int margin = grid.pixels(24);
			if (corner == null) return "x=main_w-overlay_w-" + margin + ":y=" + margin;
			return (corner.right ? "x=main_w-overlay_w-" : "x=") + margin
					+ (corner.bottom ? ":y=main_h-overlay_h-" + grid.pixels(346) : ":y=" + grid.pixels(154));
		}
		int endFrame() { return startFrame + durationFrames; }
	}

	static List<Placement> normalize(List<Placement> placements) {
		return normalize(placements, TOTAL_FRAMES);
	}

	static List<Placement> normalize(List<Placement> placements, int frames) {
		if (placements == null) return List.of();
		if (placements.size() > MAX_PLACEMENTS) throw new IllegalArgumentException("Too many visual items");
		var sorted = placements.stream().sorted(Comparator.comparing(Placement::layer)
				.thenComparingInt(Placement::startFrame)).toList();
		var ends = new EnumMap<Layer, Integer>(Layer.class);
		var ids = new HashSet<UUID>();
		for (var item : sorted) {
			if (!ids.add(item.id()) || item.sourceInFrame() < 0 || item.durationFrames() < 1
					|| item.startFrame() < ends.getOrDefault(item.layer(), 0)
					|| item.endFrame() > frames) throw new IllegalArgumentException("Invalid visual placement");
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
