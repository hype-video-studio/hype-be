package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.common.DomainException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioTranscodeSlotsTest {
	private final StudioTranscodeSlots slots = new StudioTranscodeSlots();

	@Test
	void oneLeaseCannotReleaseASecondClientsSlot() {
		var first = slots.acquire();
		assertNull(slots.tryAcquire());
		assertEquals(DomainException.Reason.LIMIT_REACHED, assertThrows(DomainException.class, slots::acquire).reason());
		first.close();
		try (var second = slots.acquire()) {
			first.close();
			assertNull(slots.tryAcquire());
		}
	}

	@Test
	void failingEncoderReturnsItsSlot() {
		assertThrows(IOException.class, () -> {
			try (var permit = slots.awaitEncoder()) {
				throw new IOException("encode failed");
			}
		});
		try (var available = slots.tryAcquire()) {
			assertNotNull(available);
		}
	}

	@Test
	void interruptedWaitDoesNotReleaseTheActiveEncoder() throws Exception {
		try (var active = slots.acquire()) {
			var waiting = new FutureTask<>(() -> assertThrows(InterruptedException.class, slots::awaitEncoder));
			var thread = Thread.startVirtualThread(waiting);
			thread.interrupt();
			waiting.get(3, TimeUnit.SECONDS);
			assertNull(slots.tryAcquire());
		}
	}
}
