package com.trendswhat.hypebe.generation.service;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.WanDevice.Machine;
import com.trendswhat.hypebe.generation.domain.WanDevice.Profile;
import com.trendswhat.hypebe.generation.domain.WanDevice.Requirements;
import com.trendswhat.hypebe.generation.domain.WanVideo;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Failed;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Instructions;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Options;
import com.trendswhat.hypebe.generation.service.WanVideoModel.Request;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.ReferenceImages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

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
		assertDoesNotThrow(() -> assertNull(wan.enhance(request, new byte[5], 4, null, null)));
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
		assertNull(older.commit());
		assertTrue(older.requirements().isEmpty());
		assertFalse(older.enhancement());
		assertFalse(older.cameraLock());
		assertTrue(Machine.fromProbe(json, json.readTree("""
				{"profiles":["STAGED"],"enhancement":true,"cameraLock":true}
				""")).cameraLock());
		assertTrue(Machine.fromProbe(json, json.readTree("""
				{"profiles":["COMPACT"],"enhancement":true}
				""")).enhancement());
	}

	@Test void probeReportsOnlyValidMemoryLimitsWithoutGrantingAccessOrLeakingRunnerFields() {
		var json = new ObjectMapper();
		var state = Machine.fromProbe(json, json.readTree("""
				{"profiles":[],"installedProfiles":["STAGED"],"problem":"BUSY","commit":0,"index":7,
				 "requirements":{"STAGED":{"memory":7400,"ram":14200,"free":6000,"available":6000,
				 "commit":9000,"loadBelow":50,"private":"hidden"},"COMPACT":{"ram":-1},"OTHER":{}}}
				"""));
		assertEquals(0, state.commit());
		assertTrue(state.profiles().isEmpty());
		assertEquals(1, state.requirements().size());
		assertEquals(new Requirements(7400, 14200, 6000, 6000, 9000, 50), state.requirements().get(Profile.STAGED));
		var response = json.readTree(json.writeValueAsBytes(state));
		assertFalse(response.has("index"));
		assertFalse(response.path("requirements").path("STAGED").has("private"));
		assertEquals(6000, response.path("requirements").path("STAGED").path("available").asInt());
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

	@Test void shortHdProfileKeepsTheSameEditorClockAndHasItsOwnFrameCount() {
		var json = new ObjectMapper();
		var state = Machine.fromProbe(json, json.readTree("""
				{"profiles":["STAGED","STAGED_HD"],"installedProfiles":["CINEMA","STAGED","STAGED_HD"]}
				"""));
		assertEquals(List.of(Profile.STAGED, Profile.STAGED_HD), state.profiles());
		assertEquals(29, Profile.STAGED_HD.frames);
		assertTrue(Profile.STAGED_HD.model.contains("720p"));
		var args = WanVideoJobs.timing(Profile.STAGED_HD.frames, 3, 4);
		assertTrue(args.get(args.indexOf("-vf") + 1).contains("setpts=N*3/(28*TB)"));
		assertEquals("72", args.get(args.indexOf("-frames:v") + 1));
		assertEquals("shot-4.mp4", args.getLast());
	}

	@Test void longerHdTakeUsesTheSameTimelineWithoutDuplicatingTheLastStep() {
		var json = new ObjectMapper();
		var state = Machine.fromProbe(json, json.readTree("""
				{"profiles":["STAGED_HD","STAGED_HD_45"]}
				"""));
		assertEquals(List.of(Profile.STAGED_HD, Profile.STAGED_HD_45), state.profiles());
		assertEquals(45, Profile.STAGED_HD_45.frames);
		var args = WanVideoJobs.timing(Profile.STAGED_HD_45.frames, 3, 0);
		assertTrue(args.get(args.indexOf("-vf") + 1).contains("setpts=N*3/(44*TB)"));
		assertEquals("72", args.get(args.indexOf("-frames:v") + 1));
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
			assertThrows(DomainException.class,
					() -> new WanVideo.Selection(id, "rev", Profile.COMPACT, bad, "waves", false, null, null, null).verify(original));
		}
		assertThrows(DomainException.class,
				() -> new WanVideo.Selection(id, "old", Profile.COMPACT, List.of(0), "waves", false, null, null, null).verify(original));
		new WanVideo.Selection(id, "rev", Profile.COMPACT, List.of(0), "waves", false, null, null, null).verify(original);
	}

	@Test void optionalReferencePreservesTheFhdCrop(@TempDir Path root) throws Exception {
		var path = root.resolve("portrait.png");
		assertNull(ReferenceImages.portraitReference(path));
		var picture = new java.awt.image.BufferedImage(1200, 1920, java.awt.image.BufferedImage.TYPE_INT_RGB);
		picture.setRGB(60, 0, 0xffc070);
		javax.imageio.ImageIO.write(picture, "png", path.toFile());
		var bytes = ReferenceImages.portraitReference(path);
		assertNotNull(bytes);
		var result = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
		assertEquals(1080, result.getWidth());
		assertEquals(1920, result.getHeight());
		assertEquals(0xffc070, result.getRGB(0, 0) & 0xffffff);
	}

	@Test void outputFollowsTheCutDurationInsteadOfLoopingTheIntro() {
		var args = WanVideoJobs.timing(49, 8, 2);
		assertEquals("192", args.get(args.indexOf("-frames:v") + 1));
		assertTrue(args.get(args.indexOf("-vf") + 1).contains("minterpolate=fps=24"));
		assertEquals("shot-2.mp4", args.getLast());
	}

	@Test void bindsEveryLocalPromptToAnExplicitCutAndKeepsLegacyRequests() {
		var photo = new Studio.Photo("urn:hype:reference:UPLOAD:1", null, "photo", "private");
		var cut = new Studio.Cut("A", "a", "s", "m", null, photo, 0, 10, false);
		var original = mock(Studio.Job.class);
		when(original.generationRevision()).thenReturn("rev");
		when(original.script()).thenReturn(new Studio.Script("trip", null, List.of(cut, cut, cut)));
		var id = UUID.randomUUID();
		var old = new tools.jackson.databind.ObjectMapper().readValue(
				"{\"requestId\":\"" + id + "\",\"revision\":\"rev\",\"profile\":\"STAGED\",\"cuts\":[0,2],\"motion\":\"waves\"}",
				WanVideo.Selection.class);
		old.verify(original);
		assertNull(old.stabilize());
		assertThrows(DomainException.class, () -> new WanVideo.Selection(
				id, "rev", Profile.STAGED, List.of(0), "waves", false, null, true, null).verify(original));
		assertEquals("waves", old.motionAt(2));
		var a = new WanVideo.Direction(0, " water ");
		var b = new WanVideo.Direction(2, "walk");
		var shots = new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0, 2), null, true, List.of(a, b), true, null);
		shots.verify(original);
		assertEquals("water", shots.motionAt(0));
		assertEquals("walk", shots.motionAt(2));
		assertThrows(IllegalArgumentException.class, () -> shots.motionAt(1));
		for (var bad : List.of(List.of(a), List.of(b, a), List.of(a, a),
				List.of(a, new WanVideo.Direction(2, "  ")), List.of(a, new WanVideo.Direction(2, "a".repeat(401))))) {
			assertThrows(DomainException.class, () ->
					new WanVideo.Selection(id, "rev", Profile.STAGED, List.of(0, 2), null, true, bad, null, null).verify(original));
		}
	}
}
