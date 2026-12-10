package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioVisualTest {
	private final StudioVisual.Asset clip = new StudioVisual.Asset(UUID.randomUUID(), "테스트.mp4", StudioVisual.Kind.VIDEO, 100);

	@Test
	void ordersReplacementBeforeOverlayAndAllowsIndependentLayers() {
		var replacement = place(StudioVisual.Layer.REPLACEMENT, 24, 36);
		var overlay = place(StudioVisual.Layer.OVERLAY, 30, 12);
		var arranged = StudioVisual.normalize(List.of(overlay, replacement));
		assertEquals(List.of(replacement, overlay), arranged);
		assertEquals(clip, StudioVisual.validateAssets(arranged, List.of(clip)).get(clip.id()));
		assertThrows(IllegalArgumentException.class, () -> StudioVisual.normalize(List.of(replacement,
				place(StudioVisual.Layer.REPLACEMENT, 30, 12))));
	}

	@Test
	void rejectsPlacementsOutsideTheProjectAndAssetsOutsideTheFlow() {
		assertThrows(IllegalArgumentException.class,
				() -> StudioVisual.normalize(List.of(place(StudioVisual.Layer.OVERLAY, 710, 12))));
		var outsideSource = place(StudioVisual.Layer.OVERLAY, 10, 101);
		assertThrows(IllegalArgumentException.class, () -> StudioVisual.validateAssets(List.of(outsideSource), List.of(clip)));
		var valid = place(StudioVisual.Layer.OVERLAY, 10, 50);
		assertThrows(IllegalArgumentException.class, () -> StudioVisual.validateAssets(List.of(valid), List.of()));
	}

	private StudioVisual.Placement place(StudioVisual.Layer layer, int start, int duration) {
		return new StudioVisual.Placement(UUID.randomUUID(), clip.id(), layer, start, 0, duration);
	}
}
