package com.trendswhat.hypebe.studio.domain;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioScriptTest {
	@Test
	void movesStoryboardPhotosAndPreservesOnlyLinksWithTheSamePredecessor() {
		var photo = new Studio.Photo("https://example.com/photo", "https://example.com", "Credit", "CC BY");
		var one = new Studio.Cut("One", "Place A", "Scene A", "Move", null, photo, 0, 5, false);
		var two = new Studio.Cut("Two", "Place B", "Scene B", "Move", "Lyric", photo, 5, 15, true);
		var three = new Studio.Cut("Three", "Place C", "Scene C", "Move", null, null, 15, 30, true);
		var script = new Studio.Script("Film", "Piano", List.of(one, two, three));
		var moved = script.reorder(List.of(2, 0, 1)).cuts();
		assertEquals(List.of(0, 15, 20), moved.stream().map(Studio.Cut::startSecond).toList());
		assertEquals(30, moved.getLast().endSecond());
		assertEquals(photo, moved.get(1).photo());
		assertEquals("Lyric", moved.getLast().lyric());
		assertFalse(moved.getFirst().continuePrevious());
		assertTrue(moved.getLast().continuePrevious());
		assertThrows(IllegalArgumentException.class, () -> script.reorder(List.of(0, 0, 1)));
	}
}
