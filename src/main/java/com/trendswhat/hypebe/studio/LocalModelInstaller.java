package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.annotation.PreDestroy;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
@ConditionalOnProperty("studio.model-store.directory")
@EnableConfigurationProperties(ModelStoreProcess.Options.class)
class LocalModelInstaller {
	enum State { INSTALLED, READY, LOW, SHORT, UNKNOWN, CONFLICT, NO_RUNNER }
	enum Phase { VERIFYING, DOWNLOADING, PREPARING, SAVING, STOPPING, DONE, CANCELLED, FAILED }
	record Volume(String name, long free, long total, boolean virtual) {}
	record Plan(String id, State state, String revision, Volume volume, long size, long extra,
			long peak, long download, boolean engine) {}
	record Catalog(long reserve, long warn, List<Plan> plans) {}
	record Selection(@NotNull @Pattern(regexp = "[a-z][a-z0-9-]{0,31}") String id,
			@NotNull @Pattern(regexp = "[0-9a-f]{64}") String revision, boolean acceptLow) {}
	record Event(Phase phase, Long bytes, Long total, String error) {}
	record Job(UUID task, String id, Phase phase, long bytes, long total, boolean active, String error) {}
	static class Unavailable extends RuntimeException {}
	static class Conflict extends RuntimeException {}

	private final ModelStoreProcess worker;
	private volatile Job latest;
	private AtomicBoolean cancellation;

	@Autowired
	LocalModelInstaller(ModelStoreProcess.Options options, ObjectMapper mapper) {
		this(new ModelStoreProcess(options, mapper));
	}

	LocalModelInstaller(ModelStoreProcess worker) {
		this.worker = worker;
	}

	synchronized Catalog catalog() {
		return worker.catalog();
	}

	Job latest() {
		return latest;
	}

	synchronized Job start(Selection request) {
		if (latest != null && latest.active()) throw new Conflict();
		Plan plan = catalog().plans().stream().filter(p -> p.id().equals(request.id())).findFirst()
				.orElseThrow(Conflict::new);
		if (!plan.revision().equals(request.revision()) || plan.extra() <= 0 || plan.volume() == null
				|| !(plan.state() == State.READY || (plan.state() == State.LOW && request.acceptLow()))) {
			throw new Conflict();
		}
		var initial = new Job(UUID.randomUUID(), request.id(), Phase.VERIFYING, 0, plan.download(), true, null);
		latest = initial;
		var cancel = new AtomicBoolean();
		cancellation = cancel;
		Thread.ofVirtual().name("local-model-install").start(() -> install(request, initial, cancel));
		return initial;
	}

	private void install(Selection request, Job initial, AtomicBoolean cancel) {
		try {
			Event result = worker.install(request, cancel, event -> update(initial, event, cancel));
			if (result.phase() == Phase.DONE) {
				completed(initial);
			} else {
				failed(initial, result.error());
			}
		} catch (RuntimeException failure) {
			failed(initial, cancel.get() ? "CANCELLED" : "UNAVAILABLE");
		}
	}

	private synchronized void update(Job initial, Event event, AtomicBoolean cancel) {
		if (cancel.get()) return;
		latest = new Job(initial.task(), initial.id(), event.phase(), event.bytes(), initial.total(), true, null);
	}

	private synchronized void completed(Job initial) {
		latest = new Job(initial.task(), initial.id(), Phase.DONE, initial.total(), initial.total(), false, null);
	}

	private synchronized void failed(Job initial, String problem) {
		boolean stopped = "CANCELLED".equals(problem);
		latest = new Job(initial.task(), initial.id(), stopped ? Phase.CANCELLED : Phase.FAILED, latest.bytes(),
				initial.total(), false, stopped ? null : problem);
	}

	synchronized Job cancel(UUID task) {
		var job = latest;
		if (job == null || !job.task().equals(task)) throw new Conflict();
		if (!job.active() || job.phase() == Phase.SAVING) return job;
		cancellation.set(true);
		latest = new Job(task, job.id(), Phase.STOPPING, job.bytes(), job.total(), true, null);
		return latest;
	}

	@PreDestroy
	synchronized void close() {
		if (latest != null && latest.active()) cancellation.set(true);
	}
}
