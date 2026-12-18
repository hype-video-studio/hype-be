package com.trendswhat.hypebe.studio;

import java.util.List;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalMovieTest {
	@Test void dividesThirtySecondsWithoutChangingTheClock() {
		for (int count=1;count<=8;count++) {
			var marks=LocalMovie.boundaries(count);
			assertEquals(0,marks.getFirst());
			assertEquals(30,marks.getLast());
			for (int i=0;i<count;i++) assertTrue(marks.get(i+1)>marks.get(i));
		}
		assertThrows(IllegalArgumentException.class,()->LocalMovie.boundaries(0));
		assertThrows(IllegalArgumentException.class,()->LocalMovie.boundaries(9));
		assertThrows(IllegalArgumentException.class,()->LocalMovie.arguments(List.of(new LocalMovie.Shot(Path.of("x"),false,2)),null));
	}

	@Test void replacesOnlyTheChosenFramesOfTheSavedMovie() {
		var original = Path.of("saved.mp4");
		var photo = new LocalMovie.Shot(Path.of("cover.jpg"), false, 6);
		var clip = new LocalMovie.Shot(Path.of("replacement.mp4"), true, 9);
		var args = LocalMovie.replaceShots(List.of(photo, clip, photo, clip), original);
		assertEquals(3, args.stream().filter("-i"::equals).count());
		assertFalse(args.contains("cover.jpg"));
		assertEquals(original.toString(), args.get(args.indexOf("-i") + 1));
		assertTrue(args.contains("0:a:0?"));
		assertEquals("copy", args.get(args.indexOf("-c:a") + 1));
		var filter = args.get(args.indexOf("-filter_complex") + 1);
		assertTrue(filter.contains("setpts=N+144"));
		assertTrue(filter.contains("gte(t,6)*lt(t,15)"));
		assertTrue(filter.contains("setpts=N+504"));
		assertTrue(filter.contains("gte(t,21)*lt(t,30)"));
		assertThrows(IllegalArgumentException.class, () -> LocalMovie.replaceShots(List.of(clip), original));
		assertThrows(IllegalArgumentException.class, () -> LocalMovie.replaceShots(java.util.Collections.nCopies(5, photo), original));
	}
}
