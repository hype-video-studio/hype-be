package com.trendswhat.hypebe.production.service;

import java.util.concurrent.Semaphore;

import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.domain.ProductionChanged;
import com.trendswhat.hypebe.production.domain.ProductionWork;
import com.trendswhat.hypebe.production.repository.ProductionRepository;
import com.trendswhat.hypebe.studio.service.LyriaMusic;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import static com.trendswhat.hypebe.production.domain.Production.Phase.*;

@Component
@ConditionalOnProperty(name="studio.worker.enabled", matchIfMissing=true)
class ProductionWorker {
	private static final org.slf4j.Logger log = LoggerFactory.getLogger(ProductionWorker.class);
	private final ProductionRepository repository;
	private final ProductionDirector director;
	private final ProductionMedia media;
	private final StudioFiles files;
	private final GeminiOmniVideoModel model;
	private final LyriaMusic music;
	private final String key;
	private final Semaphore slots = new Semaphore(3);

	ProductionWorker(ProductionRepository repository, ProductionDirector director, ProductionMedia media,
			StudioFiles files, GeminiOmniVideoModel model, LyriaMusic music, @Value("${GEMINI_API_KEY:}") String key) {
		this.repository = repository;
		this.director = director;
		this.media = media;
		this.files = files;
		this.model = model;
		this.music = music;
		this.key = key;
	}

	@TransactionalEventListener
	void queued(ProductionChanged event) {
		if (event.wakeWorker()) tick();
	}

	@Scheduled(fixedDelay=1200)
	void tick() {
		if (!slots.tryAcquire()) return;
		Thread.startVirtualThread(() -> {
			boolean processed = false;
			try {
				var next = repository.claim();
				if (next.isPresent()) {
					tick();
					run(next.get());
					processed = true;
				}
			} catch (RuntimeException e) {
				log.warn("Production queue unavailable: {}", e.getClass().getSimpleName());
			} finally {
				slots.release();
				if (processed) tick();
			}
		});
	}

	void run(ProductionWork work) {
		var p = work.state();
		var stage = p.phase;
		long start = System.nanoTime();
		try {
			if (work.expired() && !p.phase.readingVideo() && p.phase != MIX) p.error = "UNCERTAIN";
			else advance(work);
		} catch (GeminiOmniVideoModel.NotReady pending) {
			if (++p.downloadPolls >= 60) p.error = p.phase.name();
		} catch (GeminiOmniVideoModel.Unauthorized | GeminiOmniVideoModel.Quota rejected) {
			p.error = "ACCESS";
		} catch (GeminiOmniVideoModel.Rejected rejected) {
			if (p.phase == POLL_VIDEO) {
				// Only an explicit terminal provider failure permits a new paid submission.
				p.interactionId = null;
				p.phase = VIDEO;
			}
			p.error = "REJECTED";
		} catch (Exception ex) {
			if (p.phase.readingVideo() && (ex instanceof ResourceAccessException ||
					ex instanceof RestClientResponseException http && http.getStatusCode().is5xxServerError())) {
				p.downloadFailures++;
				log.warn("Production {} {} attempt {} failed: {}", work.id(), p.phase, p.downloadFailures, ex.getClass().getSimpleName());
				if (p.downloadFailures >= 3) p.error = p.phase.name();
			} else {
				log.warn("Production {} {}: {}", work.id(), p.phase, ex.getClass().getSimpleName());
				if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
				p.error = (p.phase == VIDEO || p.phase == SCORE) && !(ex instanceof RestClientResponseException response && response.getStatusCode().is4xxClientError())
						? "UNCERTAIN" : "FAILED";
			}
		}
		repository.finish(work);
		log.info("Production {} task {} {} -> {} in {} ms, error={}", work.id(), work.slot(), stage, p.phase,
				(System.nanoTime() - start) / 1_000_000, p.error);
	}

	private static boolean needsReference(Production p, int index) {
		return p.photos[index] == null && p.plan.cuts().get(index).reference();
	}

	private void advance(ProductionWork work) throws Exception {
		var id = work.id();
		var p = work.state();
		switch (p.phase) {
			case PLAN -> {
				var next = director.plan(p);
				if (p.instruction != null) p.history.add(new Production.Revision(p.instruction, next.summary()));
				p.instruction = null;
				for (int i = 0; i < 2; i++) {
					if (p.plan == null || !p.plan.cuts().get(i).equals(next.cuts().get(i))) p.photos[i] = null;
				}
				p.plan = next;
				p.phase = needsReference(p, 0) || needsReference(p, 1) ? REFERENCES : REVIEW;
			}
			case REFERENCES -> {
				boolean sameInput = p.plan.cuts().getFirst().prompt().equals(p.plan.cuts().getLast().prompt());
				try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
					for (int i = p.index; i < 2; i++) {
						if (!needsReference(p, i)) continue;
						int cut = i;
						Runnable prepare = () -> {
							try {
								p.photos[cut] = media.reference(id, p, cut);
							} catch (java.io.IOException | RuntimeException optional) {
								log.warn("Reference unavailable for {} cut {}", id, cut);
							}
						};
						// Identical image keys must see the first cut's cache entry.
						if (sameInput) prepare.run();
						else executor.execute(prepare);
					}
				}
				p.index = 0;
				p.phase = REVIEW;
			}
			case VIDEO -> {
				var photo = p.photos[p.index];
				var prompt = "Vertical 9:16 premium promotional commercial, 15 seconds. Native dialogue and ambience only. No music, no added text.\n"
						+ p.plan.cuts().get(p.index).prompt();
				var input = new GeminiOmniVideoModel.Instructions(prompt, photo == null ? null : files.storyboardPhoto(id, photo));
				var request = new GeminiOmniVideoModel.Request(input, new GeminiOmniVideoModel.Options("360p", 15),
						new GeminiOmniVideoModel.Key(key));
				p.interactionId = model.submit(request);
				p.downloadPolls = 0;
				p.downloadFailures = 0;
				p.phase = POLL_VIDEO;
			}
			case POLL_VIDEO -> {
				p.ticket = model.poll(p.interactionId, new GeminiOmniVideoModel.Key(key));
				p.interactionId = null;
				p.downloadPolls = 0;
				p.downloadFailures = 0;
				p.phase = DOWNLOAD;
			}
			case DOWNLOAD -> {
				media.download(id, p, model, new GeminiOmniVideoModel.Key(key));
				p.ticket = null;
				p.phase = work.slot() >= 0 ? COMPLETE : ++p.index == 2 ? SUGGEST : VIDEO;
			}
			case SUGGEST -> {
				p.music = director.suggest(p);
				p.phase = MUSIC;
			}
			case SCORE -> {
				p.score = media.soundtrack(id, music.generate(new GeminiOmniVideoModel.Key(key), p.mode, p.direction));
				p.phase = work.slot() >= 0 ? COMPLETE : MIX;
			}
			case MIX -> {
				media.mix(id, p.score);
				p.phase = COMPLETE;
			}
			default -> throw new IllegalStateException();
		}
	}
}
