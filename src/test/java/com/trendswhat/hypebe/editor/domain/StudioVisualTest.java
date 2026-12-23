package com.trendswhat.hypebe.editor.domain;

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

	@Test
	void overlaysRespectTheCaptionAreaAndDoNotMoveExistingProjects() {
		var old = place(StudioVisual.Layer.OVERLAY, 0, 24);
		assertEquals("x=main_w-overlay_w-24:y=24", old.position());
		assertEquals(260, old.bounds().width);
		for (var corner : StudioVisual.Corner.values()) {
			for (var size : StudioVisual.Size.values()) {
				var item = new StudioVisual.Placement(old.id(), old.assetId(), old.layer(), 0, 0, 24, corner, size);
				assertEquals(corner.right, item.position().contains("main_w"));
				assertEquals(corner.bottom, item.position().contains("main_h"));
				assertTrue(item.bounds().height + 154 < 1280 - 346);
			}
		}
	}

	private StudioVisual.Placement place(StudioVisual.Layer layer, int start, int duration) {
		return new StudioVisual.Placement(UUID.randomUUID(), clip.id(), layer, start, 0, duration);
	}
}
