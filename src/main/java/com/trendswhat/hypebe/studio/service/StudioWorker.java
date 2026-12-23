package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.GenerationProvider;
import com.trendswhat.hypebe.studio.domain.MediaGenerator;
import com.trendswhat.hypebe.studio.domain.MusicGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import static com.trendswhat.hypebe.studio.domain.Studio.AssetStatus.*;
import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;

@Component
@ConditionalOnProperty(name = "studio.worker.enabled", matchIfMissing = true)
class StudioWorker {
	private static final Logger log = LoggerFactory.getLogger(StudioWorker.class);
	private final StudioRepository jobs;
	private final StudioReferences references;
	private final StudioProviders providers;
	private final StudioFiles files;
	private final TravelDestinations destinations;

	StudioWorker(StudioRepository jobs, StudioReferences references, StudioProviders providers, StudioFiles files,
			TravelDestinations destinations) {
		this.destinations = destinations;
		this.jobs = jobs;
		this.references = references;
		this.providers = providers;
		this.files = files;
	}

	@Scheduled(fixedDelay = 1500)
	void process() {
		jobs.claim().ifPresent(job -> {
			if (job.status() == SCRIPT_PENDING) write(job);
			else render(job);
		});
	}

	private void write(Studio.Job job) {
		var script = job.script();
		if (script == null) {
			script = StudioDrafts.prepare(job, providers, jobs, references, destinations, null);
			if (script == null) return;
		}
		try {
			if (job.general()) {
				var original = job.script() == null ? script : jobs.providerDraft(job.id());
				references.resolveGeneral(job.id(), script, original, progress -> jobs.checkpointScript(job, progress))
						.ifPresent(resolved -> jobs.finish(job, REVIEW, resolved, null, 0));
				return;
			}
			if (job.script() != null) ProviderMedia.check(destinations, job.prompt(), script);
			references.resolve(job.id(), script, progress -> jobs.checkpointScript(job, progress))
					.ifPresent(resolved -> jobs.finish(job, REVIEW, resolved, null, 0));
		} catch (IOException | RuntimeException ex) {
			log.warn("Photo lookup failed for flow {} ({})", job.id(), ex.getClass().getSimpleName());
			jobs.finish(job, REVIEW, null, "PHOTO_LOOKUP_FAILED", 0);
		}
	}

	private void render(Studio.Job job) {
		var assets = new ArrayList<>(job.assets());
		if (assets.stream().anyMatch(asset -> asset.status() == SUBMITTING)) {
			jobs.finish(job, VIDEO_UNCERTAIN, job.script(), "SUBMISSION_UNCERTAIN", 0);
			return;
		}
		if (assets.isEmpty()) {
			jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_UNAVAILABLE", 0);
			return;
		}
		try {
			for (int index = 0; index < assets.size(); index++) {
				var asset = assets.get(index);
				if (asset.status() == READY && files.hasStoredAsset(job.id(), asset)) continue;
				if (asset.status() == FAILED) {
					fail(job, asset, "VIDEO_REJECTED");
					return;
				}
				var adapter = providers.forAsset(asset);
				if (asset.status() == WAITING) {
					if (adapter == null || !adapter.available()) fail(job, asset, "VIDEO_UNAVAILABLE");
					else submit(job, assets, index, asset, adapter);
				} else {
					collect(job, assets, index, asset, adapter);
				}
				return;
			}
			if (!jobs.checkpoint(job, assets)) return;
			StudioAssembler.assemble(files, job, assets);
			jobs.finish(job, COMPLETE, job.script(), null, 0);
		} catch (IOException | RuntimeException ex) {
			log.warn("Could not assemble flow {} ({})", job.id(), ex.getClass().getSimpleName());
			jobs.finish(job, VIDEO_FAILED, job.script(), "VIDEO_FAILED", 0);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private void submit(Studio.Job job, List<Studio.Asset> assets, int index,
			Studio.Asset asset, GenerationProvider adapter) {
		// Validate even a job queued before the current policy. Do this before
		// marking a charge as potentially in flight.
		ProviderMedia.check(destinations, job, job.script());
		if (adapter instanceof MediaGenerator) ProviderMedia.checkImages(job.script());
		var approved = ProviderMedia.project(job.script(), jobs.providerDraft(job.id()),
				adapter instanceof MusicGenerator && job.selection().audioMode() == Studio.AudioMode.VOCAL, job.general());
		assets.set(index, asset.withStatus(SUBMITTING, null, null));
		if (!jobs.checkpoint(job, assets)) return;
		String ticket;
		try {
			ticket = adapter instanceof MediaGenerator video
					? video.submitSegment(job.id(), asset.segment(), approved.cuts())
					: ((MusicGenerator) adapter).submit(approved, job.selection().audioMode());
		} catch (MediaGenerator.QueueFull ex) {
			defer(job, assets, index, asset, "QUEUE_FULL", 30, 10, ex.retryAfterSeconds());
			return;
		} catch (MediaGenerator.QuotaExhausted ex) {
			assets.set(index, asset.withStatus(FAILED, null, null));
			if (jobs.checkpoint(job, assets)) fail(job, asset, "VIDEO_QUOTA_EXHAUSTED");
			return;
		} catch (MediaGenerator.Rejected ex) {
			assets.set(index, asset.withStatus(FAILED, null, null));
			if (jobs.checkpoint(job, assets)) fail(job, asset, "VIDEO_REJECTED");
			return;
		} catch (RuntimeException ex) {
			log.warn("Unconfirmed media submission for flow {} asset {} ({})", job.id(), index, ex.getClass().getSimpleName());
			jobs.finish(job, VIDEO_UNCERTAIN, job.script(), "SUBMISSION_UNCERTAIN", 0);
			return;
		}
		saveAndContinue(job, assets, index, asset.withStatus(SUBMITTED, ticket, null));
	}

	private void collect(Studio.Job job, List<Studio.Asset> assets, int index, Studio.Asset asset,
			GenerationProvider adapter) throws IOException, InterruptedException {
		if (asset.remoteId() == null) {
			fail(job, asset, "VIDEO_UNAVAILABLE");
			return;
		}
		var hash = files.storedHash(job.id(), asset);
		if (hash != null && (asset.contentHash() == null || asset.contentHash().equals(hash))) {
			saveAndContinue(job, assets, index, asset.stored(hash));
			return;
		}
		if (adapter == null || !adapter.canRead()) {
			fail(job, asset, "VIDEO_UNAVAILABLE");
			return;
		}
		var submitted = asset.status() == READY ? asset.forPolling() : asset;
		try {
			var result = asset.status() == READY && asset.url() != null
					? new GenerationProvider.Result(asset.url(), null)
					: adapter instanceof GenerationProvider.ProgressReporting tracked
						? tracked.poll(asset.remoteId())
						: new GenerationProvider.Result(adapter.result(asset.remoteId()), null);
			var locator = result.locator();
			if (locator == null) {
				var observed = submitted.withProgress(result.progress());
				if (submitted.submittedAt() > 0 && Instant.now().getEpochSecond() - submitted.submittedAt() > 3600) {
					fail(job, asset, "POLL_TIMEOUT");
				} else if (submitted.submittedAt() == 0) {
					saveAndContinue(job, assets, index, observed.forPolling());
				} else {
					assets.set(index, observed);
					if (jobs.checkpoint(job, assets)) jobs.finish(job, VIDEO_PENDING, job.script(), null, 8);
				}
				return;
			}
			var localHash = files.storeAsset(job.id(), submitted, locator, adapter);
			saveAndContinue(job, assets, index, submitted.stored(localHash));
		} catch (MediaGenerator.TaskFailed ex) {
			assets.set(index, asset.withStatus(FAILED, asset.remoteId(), null));
			var reason = ex instanceof MediaGenerator.QuotaExhausted ? "VIDEO_QUOTA_EXHAUSTED" : "VIDEO_REJECTED";
			if (jobs.checkpoint(job, assets)) fail(job, asset, reason);
		} catch (MediaGenerator.QueueFull ex) {
			defer(job, assets, index, submitted, "RESULT_RETRY", 12, 8, ex.retryAfterSeconds());
		} catch (RestClientResponseException ex) {
			int code = ex.getStatusCode().value();
			if (code == 401 || code == 403) fail(job, asset, "VIDEO_UNAVAILABLE");
			else defer(job, assets, index, submitted, "RESULT_RETRY", 12, 8, StudioHttp.retryAfter(ex));
		} catch (RestClientException | IOException ex) {
			defer(job, assets, index, submitted, "RESULT_RETRY", 12, 8, 0);
		} catch (RuntimeException ex) {
			fail(job, asset, "RESULT_UNAVAILABLE");
		}
	}

	private void saveAndContinue(Studio.Job job, List<Studio.Asset> assets, int index, Studio.Asset updated) {
		assets.set(index, updated);
		if (jobs.checkpoint(job, assets)) jobs.finish(job, VIDEO_PENDING, job.script(), null, 0);
	}

	private void defer(Studio.Job job, List<Studio.Asset> assets, int index, Studio.Asset asset,
			String reason, int baseSeconds, int maximumRetries, int retryAfter) {
		var deferred = asset.deferred();
		assets.set(index, deferred);
		if (!jobs.checkpoint(job, assets)) return;
		if (deferred.retryCount() >= maximumRetries) {
			fail(job, asset, reason.equals("QUEUE_FULL") ? "QUEUE_TIMEOUT" : "RESULT_UNAVAILABLE");
		} else {
			int delay = Math.max(retryAfter, Math.min(180, baseSeconds * (1 << Math.min(4, deferred.retryCount() - 1))));
			jobs.finish(job, VIDEO_PENDING, job.script(), reason, delay);
		}
	}

	private void fail(Studio.Job job, Studio.Asset asset, String reason) {
		jobs.finish(job, VIDEO_FAILED, job.script(), asset.segment() == null ? "MUSIC_FAILED" : reason, 0);
	}
}
