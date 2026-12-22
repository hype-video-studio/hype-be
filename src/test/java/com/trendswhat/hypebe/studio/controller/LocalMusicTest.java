package com.trendswhat.hypebe.studio.controller;

import java.nio.file.Path;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.trendswhat.hypebe.auth.repository.UserRepository;
import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.LocalMusic;
import com.trendswhat.hypebe.studio.service.LocalMusicService;
import jakarta.validation.Validation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalMusicTest {
	private static final String STYLE = "물결 산책";
	private static final LocalMusicDtos.Request REQUEST = new LocalMusicDtos.Request(STYLE, false);
	private static final DefaultCsrfToken CSRF = new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "test-token");
	private final UUID project = UUID.randomUUID();
	private final Principal owner = mock(Principal.class);
	private final UserRepository users = mock(UserRepository.class);
	private final StudioRepository projects = mock(StudioRepository.class);
	private final TravelDestinations destinations = mock(TravelDestinations.class);
	private final LocalMusic model = mock(LocalMusic.class);
	private final LocalMusicService service = new LocalMusicService(projects, destinations, model);
	private final LocalMusicController controller = new LocalMusicController(new AuthService(users), service);

	LocalMusicTest() {
		when(owner.getName()).thenReturn("owner");
		when(users.idForSubject("owner")).thenReturn(1L);
		saveJob(Studio.Status.COMPLETE, List.of());
	}

	@AfterEach
	void stop() {
		service.stop();
	}

	@Test
	void usesBoundedInstrumentalRequestsForKnownPresets(@TempDir Path emptyInstall) {
		assertFalse(new LocalMusic(new ObjectMapper(), emptyInstall).installed());
		assertFalse(MusicPresets.supports(null));
		assertFalse(MusicPresets.supports("obsolete preset"));
		assertThrows(IllegalArgumentException.class, () -> LocalMusic.request("obsolete preset", false));

		var plain = LocalMusic.request(STYLE, false);
		assertEquals(Studio.TOTAL_SECONDS, plain.get("duration"));
		assertEquals(8, plain.get("inference_steps"));
		assertEquals("mp3", plain.get("output_format"));
		assertEquals("[Instrumental]", plain.get("lyrics"));
		assertTrue((int) plain.get("seed") >= 0);
		assertTrue(plain.get("caption").toString().contains("No drums or percussion."));
		assertTrue(LocalMusic.request(STYLE, true).get("caption").toString().contains("tasteful drums."));
	}

	@Test
	void rejectsInvalidRequestFieldsAndStalePresetNames() {
		try (var validatorFactory = Validation.buildDefaultValidatorFactory()) {
			var validator = validatorFactory.getValidator();
			assertTrue(validator.validate(REQUEST).isEmpty());
			assertFalse(validator.validate(new LocalMusicDtos.Request(" ", false)).isEmpty());
			assertFalse(validator.validate(new LocalMusicDtos.Request("x".repeat(25), false)).isEmpty());
			assertFalse(validator.validate(new LocalMusicDtos.Request(STYLE, null)).isEmpty());
		}
		expect(DomainException.Reason.INVALID_INPUT, () ->
				controller.compose(project, owner, new LocalMusicDtos.Request("obsolete preset", false)));
		verifyNoInteractions(model, destinations);
	}

	@Test
	void checksProjectEligibilityAndTravelBeforeUsingModel() {
		expect(DomainException.Reason.MISSING, () -> controller.compose(UUID.randomUUID(), owner, REQUEST));
		saveJob(Studio.Status.VIDEO_PENDING, List.of());
		expect(DomainException.Reason.CONFLICT, () -> controller.compose(project, owner, REQUEST));
		saveJob(Studio.Status.REVIEW, List.of("경복궁"));
		doThrow(new TravelDestination.Required()).when(destinations).require("saved prompt");
		assertThrows(TravelDestination.Required.class, () -> controller.compose(project, owner, REQUEST));
		verify(destinations).require("saved prompt");
		verifyNoInteractions(model);
	}

	@Test
	void reportsMissingInstallationAndBlocksBelowMemoryFloor() throws Exception {
		expect(DomainException.Reason.UNAVAILABLE, () -> controller.compose(project, owner, REQUEST));
		when(model.installed()).thenReturn(true);
		var minimum = controller.inspect(project, owner, CSRF).getBody().requiredMiB();
		when(model.availableMiB()).thenReturn(minimum - 1);
		expect(DomainException.Reason.INSUFFICIENT_RESOURCES, () -> controller.compose(project, owner, REQUEST));
		verify(model, never()).compose(anyString(), anyBoolean());
	}

	@Test
	void keepsPreviewOwnerScopedAndReleasesWorkerAfterCancellation() throws Exception {
		when(model.installed()).thenReturn(true);
		var minimum = controller.inspect(project, owner, CSRF).getBody().requiredMiB();
		when(model.availableMiB()).thenReturn(minimum);

		var entered = new CountDownLatch(1);
		var worker = new AtomicReference<Thread>();
		var bytes = new byte[] {1, 2, 3};
		when(model.compose(STYLE, false)).thenAnswer(call -> {
			worker.set(Thread.currentThread());
			entered.countDown();
			new CountDownLatch(1).await();
			throw new AssertionError("Expected worker to be interrupted");
		}).thenAnswer(call -> {
			worker.set(Thread.currentThread());
			return bytes;
		});

		var first = controller.compose(project, owner, REQUEST).getBody();
		assertTrue(entered.await(5, TimeUnit.SECONDS));
		assertEquals("RUNNING", controller.inspect(project, owner, CSRF).getBody().latest().state());
		expect(DomainException.Reason.CONFLICT, () -> controller.preview(project, first.id(), owner));
		expect(DomainException.Reason.LIMIT_REACHED, () -> controller.compose(project, owner, REQUEST));

		var otherOwner = mock(Principal.class);
		when(otherOwner.getName()).thenReturn("other");
		when(users.idForSubject("other")).thenReturn(2L);
		var saved = projects.find(project, 1L);
		when(projects.find(project, 2L)).thenReturn(saved);
		assertNull(controller.inspect(project, otherOwner, CSRF).getBody().latest());
		expect(DomainException.Reason.MISSING, () -> controller.preview(project, first.id(), otherOwner));
		expect(DomainException.Reason.MISSING, () -> controller.cancel(project, first.id(), otherOwner));

		controller.cancel(project, first.id(), owner);
		join(worker.get());
		assertEquals("CANCELLED", controller.inspect(project, owner, CSRF).getBody().latest().state());

		worker.set(null);
		var second = controller.compose(project, owner, REQUEST).getBody();
		// The second response can race the fast mock. Status polling waits for the worker's final state.
		org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() ->
				"READY".equals(controller.inspect(project, owner, CSRF).getBody().latest().state()));
		join(worker.get());
		expect(DomainException.Reason.MISSING, () -> controller.preview(project, first.id(), owner));
		assertArrayEquals(bytes, controller.preview(project, second.id(), owner).getBody());
		verify(projects, atLeastOnce()).find(project, 1L);
		verify(projects, atLeastOnce()).find(project, 2L);
		verifyNoMoreInteractions(projects);
		verifyNoInteractions(destinations);
	}

	private void saveJob(Studio.Status status, List<String> itinerary) {
		var selection = new Studio.Selection("story", "title", "hook", Studio.AudioMode.SILENT, itinerary);
		var job = new Studio.Job(project, "saved prompt", status, selection, mock(Studio.Script.class), List.of(),
				null, null, null, null, null, null, null);
		when(projects.find(project, 1L)).thenReturn(Optional.of(job));
	}

	private static void expect(DomainException.Reason reason, Executable call) {
		assertEquals(reason, assertThrows(DomainException.class, call).reason());
	}

	private static void join(Thread worker) throws InterruptedException {
		worker.join(5000);
		assertFalse(worker.isAlive(), "Music worker did not finish");
	}
}
