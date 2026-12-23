package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.trendswhat.hypebe.generation.controller.ModelInstallController;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Catalog;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Event;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Job;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Phase;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Plan;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Selection;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.State;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Volume;
import com.trendswhat.hypebe.generation.service.LocalModelInstaller.Conflict;
import com.trendswhat.hypebe.generation.service.LocalModelInstaller.Unavailable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LocalModelInstallerTest {
	private static final String REVISION = "1".repeat(64);
	private static final Selection CHOICE = new Selection("compact", REVISION, true);

	private ModelStoreProcess worker(State state) {
		var worker = mock(ModelStoreProcess.class);
		var plan = new Plan("compact", state, REVISION, new Volume("E:", 18000, 30000, true),
				32, 30, 35, 26, true);
		when(worker.catalog()).thenReturn(new Catalog(1, 10, List.of(plan)));
		return worker;
	}

	@Test void blockedOrOutdatedRequestsNeverDownloadAnything() {
		for (State state : List.of(State.INSTALLED, State.NO_RUNNER, State.SHORT, State.UNKNOWN, State.CONFLICT)) {
			var worker = worker(state);
			var service = new LocalModelInstaller(worker);
			assertThrows(Conflict.class, () -> service.start(CHOICE));
			verify(worker, never()).install(any(), any(), any());
		}
		var worker = worker(State.LOW);
		var service = new LocalModelInstaller(worker);
		assertThrows(Conflict.class, () -> service.start(new Selection("compact", REVISION, false)));
		assertThrows(Conflict.class, () -> service.start(new Selection("other", REVISION, true)));
		assertThrows(Conflict.class, () -> service.start(new Selection("compact", "2".repeat(64), true)));
		verify(worker, never()).install(any(), any(), any());
	}

	@Test void onlyOneJobRunsAndCancellationUsesTheMatchingTask() throws InterruptedException {
		var worker = worker(State.LOW);
		var service = new LocalModelInstaller(worker);
		var started = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		when(worker.install(any(), any(), any())).thenAnswer(call -> {
			AtomicBoolean cancelled = call.getArgument(1);
			Consumer<Event> send = call.getArgument(2);
			send.accept(new Event(Phase.DOWNLOADING, 10L, 26L, null));
			started.countDown();
			if (!finish.await(5, TimeUnit.SECONDS) || !cancelled.get()) throw new IOException();
			return new Event(Phase.FAILED, null, null, "CANCELLED");
		});
		Job running = service.start(CHOICE);
		try {
			assertTrue(started.await(5, TimeUnit.SECONDS));
			assertEquals(10, service.latest().bytes());
			assertThrows(Conflict.class, () -> service.start(CHOICE));
			assertThrows(Conflict.class, () -> service.cancel(UUID.randomUUID()));
			assertEquals(Phase.STOPPING, service.cancel(running.task()).phase());
		} finally {
			finish.countDown();
		}
		assertEquals(Phase.CANCELLED, finished(service).phase());
		assertFalse(service.cancel(running.task()).active());
	}

	@Test void endStatesHaveAccurateProgressAndCanBeRetried() {
		var worker = worker(State.READY);
		doThrow(new Unavailable()).doReturn(new Event(Phase.DONE, null, null, null))
				.when(worker).install(any(), any(), any());
		var service = new LocalModelInstaller(worker);
		var first = service.start(CHOICE);
		assertEquals("UNAVAILABLE", finished(service).error());
		var second = service.start(CHOICE);
		assertNotEquals(first.task(), second.task());
		Job done = finished(service);
		assertEquals(Phase.DONE, done.phase());
		assertEquals(done.total(), done.bytes());
	}

	@Test void theInstallerIsLimitedToTheLocalGateway() {
		var controller = new ModelInstallController(null);
		var response = new MockHttpServletResponse();
		var request = new MockHttpServletRequest("POST", "/api/studio/device/models/install");
		request.setRemoteAddr("127.0.0.1");
		request.addHeader("Host", "127.0.0.1:13047");
		request.addHeader("X-Hype-Offline", "1");
		assertThrows(ResponseStatusException.class, () -> controller.local(request, response));
		request.addHeader("Origin", "http://127.0.0.1:13047");
		controller.local(request, response);
		assertEquals("private, no-store", response.getHeader("Cache-Control"));
		request.addHeader("Sec-Fetch-Site", "cross-site");
		assertThrows(ResponseStatusException.class, () -> controller.local(request, response));
		request.removeHeader("Sec-Fetch-Site");
		request.setRemoteAddr("192.0.2.1");
		assertThrows(ResponseStatusException.class, () -> controller.local(request, response));
		request.setRemoteAddr("127.0.0.1");
		request.removeHeader("X-Hype-Offline");
		assertThrows(ResponseStatusException.class, () -> controller.local(request, response));
	}

	@Test void aMissingInstallerDoesNotRunAnotherProgram(@TempDir Path empty) {
		var worker = new ModelStoreProcess(new ModelStoreProcess.Options(empty, "E"), new ObjectMapper());
		assertThrows(Unavailable.class, worker::catalog);
	}

	private static Job finished(LocalModelInstaller service) {
		return assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
			while (service.latest().active()) Thread.sleep(5);
			return service.latest();
		});
	}
}
