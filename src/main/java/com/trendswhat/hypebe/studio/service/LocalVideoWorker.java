package com.trendswhat.hypebe.studio.service;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The editor can be refreshed while the local photo movie is being assembled. */
@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalVideoWorker {
	private static final Logger log = LoggerFactory.getLogger(LocalVideoWorker.class);
	private final StudioRepository jobs;
	private final LocalStoryboards local;

	LocalVideoWorker(StudioRepository jobs, LocalStoryboards local) {
		this.jobs = jobs;
		this.local = local;
	}

	@Scheduled(fixedDelay = 1000)
	void work() {
		jobs.claimLocalVideo().ifPresent(job -> jobs.localVideoOwner(job).ifPresent(owner -> {
			try {
				local.render(job, owner);
			} catch (RuntimeException error) {
				if (error instanceof DomainException failure && failure.reason() == DomainException.Reason.LIMIT_REACHED) {
					jobs.finish(job, Studio.Status.VIDEO_PENDING, null, "LOCAL_COMPOSE", 3);
					return;
				}
				log.warn("Photo movie composition stopped for {} ({})", job.id(), error.getClass().getSimpleName());
				jobs.finish(job, Studio.Status.VIDEO_FAILED, null,
						error instanceof LocalStoryboards.MusicFailure ? "MUSIC_FAILED" : "LOCAL_COMPOSE_FAILED", 0);
			}
		}));
	}
}
