package com.trendswhat.hypebe.studio;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static com.trendswhat.hypebe.studio.WanVideoModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WanVideoModelTest {
	@Test void anAbsentRunnerCannotInitiateAnyRemoteCall(@TempDir Path root) {
		var wan = new WanVideoModel(new ObjectMapper(), root.resolve("missing-config"));
		assertTrue(wan.inspect().profiles().isEmpty());
		assertTrue(wan.inspect().installedProfiles().isEmpty());
		assertEquals("NOT_INSTALLED", wan.inspect().problem());
		var request = new Request(new Instructions("private", new byte[8]),
				new Options(Profile.COMPACT, 1), ignored -> {}, new AtomicBoolean());
		assertThrows(Failed.class, () -> wan.call(request));
		assertFalse(request.toString().contains("private"));
		assertDoesNotThrow(() -> assertNull(wan.enhance(request, new byte[5], 4)));
	}

	@Test void installedVideoProfilesAreInformationalEvenWhenTheDeviceIsBusy() {
		var json = new ObjectMapper();
		var busy = Machine.fromProbe(json, json.readTree("""
				{"profiles":[],"installedProfiles":["COMPACT","DETAIL","CINEMA"],"problem":"BUSY"}
				"""));
		assertEquals(List.of(Profile.COMPACT, Profile.DETAIL, Profile.CINEMA), busy.installedProfiles());
		assertTrue(busy.profiles().isEmpty());
		assertEquals("BUSY", busy.problem());
		var older = Machine.fromProbe(json, json.readTree("""
				{"profiles":["COMPACT"],"problem":null}
				"""));
		assertEquals(List.of(Profile.COMPACT), older.profiles());
		assertEquals(older.profiles(), older.installedProfiles());
		assertFalse(older.enhancement());
		assertTrue(Machine.fromProbe(json, json.readTree("""
				{"profiles":["COMPACT"],"enhancement":true}
				""")).enhancement());
	}

	@Test void stagedCinemaHasItsOwnFrameCountAndSharesTheInstalledWan22Weights() {
		var json = new ObjectMapper();
		var state = Machine.fromProbe(json, json.readTree("""
				{"profiles":["COMPACT","STAGED"],"installedProfiles":["COMPACT","DETAIL","CINEMA","STAGED"]}
				"""));
		assertEquals(List.of(Profile.COMPACT, Profile.STAGED), state.profiles());
		assertEquals(65, Profile.STAGED.frames);
		assertEquals("Wan 2.2", Profile.STAGED.model);
		assertEquals("Wan 2.2", Profile.CINEMA.model);
		assertEquals("Wan 2.1", Profile.DETAIL.model);
		var args = WanVideoJobs.timing(Profile.STAGED.frames, 4, 0);
		assertTrue(args.get(args.indexOf("-vf") + 1).contains("setpts=N*4/(64*TB)"));
		assertEquals("96", args.get(args.indexOf("-frames:v") + 1));
	}

	@Test void staleDuplicateAndUnsupportedShotsAreRejected() {
		var photo = new Studio.Photo("urn:hype:reference:UPLOAD:1", null, "photo", "private");
		var card = new Studio.Photo("urn:hype:card:2", null, "card", "generated");
		var a = new Studio.Cut("A", "a", "s", "m", null, photo, 0, 15, false);
		var b = new Studio.Cut("B", "b", "s", "m", null, card, 15, 30, false);
		var original = mock(Studio.Job.class);
		when(original.generationRevision()).thenReturn("rev");
		when(original.script()).thenReturn(new Studio.Script("trip", null, List.of(a, b)));
		var id = UUID.randomUUID();
		for (var bad : List.of(List.of(-1), List.of(0, 0), List.of(1), List.of(3))) {
			assertThrows(ResponseStatusException.class,
					() -> new WanVideoJobs.Selection(id, "rev", Profile.COMPACT, bad, "waves", false).verify(original));
		}
		assertThrows(ResponseStatusException.class,
				() -> new WanVideoJobs.Selection(id, "old", Profile.COMPACT, List.of(0), "waves", false).verify(original));
		new WanVideoJobs.Selection(id, "rev", Profile.COMPACT, List.of(0), "waves", false).verify(original);
	}

	@Test void outputFollowsTheCutDurationInsteadOfLoopingTheIntro() {
		var args = WanVideoJobs.timing(49, 8, 2);
		assertEquals("192", args.get(args.indexOf("-frames:v") + 1));
		assertTrue(args.get(args.indexOf("-vf") + 1).contains("minterpolate=fps=24"));
		assertEquals("shot-2.mp4", args.getLast());
	}
}
