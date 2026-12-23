package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos.Menu;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos.Request;
import com.trendswhat.hypebe.studio.dto.LocalMusicDtos.Status;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** One local inference at a time. The preview is never a project asset until added via audio-edit/media. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalMusicService {
	private final StudioRepository projects;
	private final TravelDestinations destinations;
	private final LocalMusic model;
	private Preview latest;

	public LocalMusicService(StudioRepository projects, TravelDestinations destinations, LocalMusic model) {
		this.projects = projects;
		this.destinations = destinations;
		this.model = model;
	}

	private static final class Preview {
		final UUID id = UUID.randomUUID();
		final UUID project;
		final long owner;
		final Request request;
		final long start = System.nanoTime();
		final Thread thread;
		volatile byte[] audio;
		volatile long end;
		volatile String state = "RUNNING";

		Preview(UUID project, long owner, Request request, LocalMusic model) {
			this.project = project;
			this.owner = owner;
			this.request = request;
			this.thread = Thread.ofVirtual().name("local-music").unstarted(() -> {
				try {
					audio = model.compose(request.style(), request.percussion());
				} catch (InterruptedException stopped) {
					Thread.currentThread().interrupt();
				} catch (IOException | RuntimeException failed) {
					// A failed composition never substitutes a browser preset or a stock recording.
				} finally {
					end = System.nanoTime();
					state = Thread.currentThread().isInterrupted() ? "CANCELLED" : audio == null ? "FAILED" : "READY";
				}
			});
		}

		Status status() {
			var current = state;
			long now = current.equals("RUNNING") ? System.nanoTime() : end;
			return new Status(id, request.style(), request.percussion(), current, TimeUnit.NANOSECONDS.toSeconds(now - start));
		}
	}

	private Studio.Job project(UUID id, long owner) {
		var job = projects.find(id, owner).orElseThrow(DomainException::missing);
		if (job.script() == null || job.selection() == null || !(job.status() == Studio.Status.COMPLETE || job.scriptEditable()))
			throw DomainException.conflict();
		return job;
	}

	private synchronized Preview find(UUID id, long owner) {
		return latest != null && latest.owner == owner && latest.project.equals(id) ? latest : null;
	}

	public Menu inspect(UUID id, long owner, String csrf) {
		project(id, owner);
		var preview = find(id, owner);
		return new Menu(model.installed(),
				model.availableMiB(), LocalMusic.MINIMUM_MIB, preview == null ? null : preview.status(), csrf);
	}

	public Status compose(UUID id, long owner, Request request) {
		var job = project(id, owner);
		if (!MusicPresets.supports(request.style())) throw DomainException.invalid();
		// Imported media and the sample have no idea route. No client text is ever passed to the model.
		if (!job.selection().itinerary().isEmpty()) destinations.require(job.prompt());
		synchronized (this) {
			if (latest != null && latest.thread.isAlive()) throw DomainException.limitReached();
			if (!model.installed()) throw DomainException.unavailable();
			var memory = model.availableMiB();
			if (memory >= 0 && memory < LocalMusic.MINIMUM_MIB) throw new DomainException(DomainException.Reason.INSUFFICIENT_RESOURCES);
			latest = new Preview(id, owner, request, model);
			latest.thread.start();
			return latest.status();
		}
	}

	private Preview owned(UUID id, UUID ticket, long owner) {
		project(id, owner);
		var preview = find(id, owner);
		if (preview == null || !preview.id.equals(ticket)) throw DomainException.missing();
		return preview;
	}

	public byte[] preview(UUID id, UUID ticket, long owner) {
		var preview = owned(id, ticket, owner);
		if (!preview.state.equals("READY")) throw DomainException.conflict();
		return preview.audio;
	}

	public void cancel(UUID id, UUID ticket, long owner) {
		owned(id, ticket, owner).thread.interrupt();
	}

	@PreDestroy
	public synchronized void stop() {
		if (latest != null) latest.thread.interrupt();
	}
}
