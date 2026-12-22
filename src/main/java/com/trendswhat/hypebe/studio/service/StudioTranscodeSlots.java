package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.common.DomainException;
import org.springframework.stereotype.Component;

@Component
public class StudioTranscodeSlots {
	private final Semaphore slots = new Semaphore(1);

	// Interactive requests fail fast. Background work may wait or defer without resubmitting.
	public Permit acquire() {
		var permit = tryAcquire();
		if (permit == null) throw DomainException.limitReached();
		return permit;
	}

	public Permit tryAcquire() {
		return slots.tryAcquire() ? new Permit() : null;
	}

	public Permit awaitEncoder() throws InterruptedException, IOException {
		if (!slots.tryAcquire(3, TimeUnit.MINUTES)) throw new IOException("Video encoder unavailable");
		return new Permit();
	}

	public final class Permit implements AutoCloseable {
		private boolean released;

		private Permit() {}

		@Override
		public synchronized void close() {
			if (!released) {
				released = true;
				slots.release();
			}
		}
	}
}
