package com.trendswhat.hypebe.studio;

import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Component;

@Component
class StudioTranscodeSlots {
	private final Semaphore slots = new Semaphore(1);

	boolean tryAcquire() { return slots.tryAcquire(); }
	void release() { slots.release(); }
}
