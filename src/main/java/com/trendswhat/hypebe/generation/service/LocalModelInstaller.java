package com.trendswhat.hypebe.generation.service;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.trendswhat.hypebe.generation.domain.ModelInstallation.Catalog;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Event;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Job;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Phase;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Plan;
import com.trendswhat.hypebe.generation.domain.ModelInstallation.Selection;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
@ConditionalOnProperty("studio.model-store.directory")
@EnableConfigurationProperties(ModelStoreProcess.Options.class)
public class LocalModelInstaller {
	public static class Unavailable extends RuntimeException {}
	public static class Conflict extends RuntimeException {}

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

	public synchronized Catalog catalog() {
		return worker.catalog();
	}

	public Job latest() {
		return latest;
	}

	public synchronized Job start(Selection request) {
		if (latest != null && latest.active()) throw new Conflict();
		Plan plan = catalog().plans().stream().filter(p -> p.id().equals(request.id())).findFirst()
				.orElseThrow(Conflict::new);
		if (!plan.accepts(request)) throw new Conflict();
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

	public synchronized Job cancel(UUID task) {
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
