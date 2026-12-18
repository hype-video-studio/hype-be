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
}
