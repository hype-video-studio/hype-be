package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.domain.StudioRedo;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos.RecoveryRequest;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos.RedoRequest;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos.VideoRequest;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.stereotype.Service;

import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;

@Service
public class StudioVideoService {
	private final StudioRepository jobs;
	private final StudioProviders providers;
	private final StudioFiles files;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;
	private final StudioQueries queries;

	public StudioVideoService(StudioRepository jobs, StudioProviders providers,
			StudioFiles files, StudioReferences references, Optional<LocalStoryboards> local,
			TravelDestinations destinations, StudioQueries queries) {
		this.jobs = jobs;
		this.providers = providers;
		this.files = files;
		this.references = references;
		this.local = local.orElse(null);
		this.destinations = destinations;
		this.queries = queries;
	}

	public StudioDtos.View view(UUID id, long owner) {
		return queries.view(id, owner);
	}

	public StudioDtos.Submission createVideo(UUID id, long owner, VideoRequest request) {
		var job = queries.load(id, owner);
		if (!request.confirmed() || request.revision() == null || job.script() == null) {
			throw DomainException.conflict();
		}
		if (job.status() == VIDEO_PENDING || job.status() == COMPLETE) {
			return new StudioDtos.Submission(queries.view(job), true);
		}
		if (job.status() != REVIEW && job.status() != VIDEO_FAILED) throw DomainException.conflict();
		var view = queries.view(job);
		if (!request.revision().equals(view.videoRevision())) throw DomainException.conflict();
		for (int index = 0; index < job.script().cuts().size(); index++) {
			var photo = job.script().cuts().get(index).photo();
			if (photo == null || !Files.isRegularFile(files.photo(id, photo))) {
				throw DomainException.conflict();
			}
		}
		if (local != null) {
			if (job.renderId() != null || job.publishedRenderId() != null)
				throw DomainException.conflict();
			if (job.usesGeneratedMusic()) {
				destinations.require(job.prompt());
				if (job.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL || !local.instrumentalAvailable())
					throw DomainException.unavailable();
			}
			if (job.localPipeline()) {
				if (!jobs.requestVideo(job, owner, List.of())) throw DomainException.conflict();
				return new StudioDtos.Submission(queries.view(id, owner), true);
			}
			local.render(job, owner);
			return new StudioDtos.Submission(queries.view(id, owner), false);
		}
		ProviderMedia.check(destinations, job, job.script());
		ProviderMedia.checkImages(job.script());
		if (job.usesGeneratedMusic() && job.selection().audioMode() == Studio.AudioMode.VOCAL)
			ProviderMedia.project(job.script(), jobs.providerDraft(job.id()), true, job.general());
		if (job.scriptEditable() && !references.complete(id, job.script())) {
			throw DomainException.conflict();
		}
		var assets = new ArrayList<>(queries.videoAssetsForPlan(job).stream().map(Studio.Asset::retry).toList());
		if (assets.isEmpty()) {
			var media = providers.video();
			if (media == null || !media.available()) throw DomainException.unavailable();
			if (view.videoPlan() == null) throw DomainException.processingFailed();
			for (var segment : view.videoPlan().segments()) assets.add(Studio.Asset.waiting(media.id(), segment));
		}
		if (job.usesGeneratedMusic()) {
			var track = job.audioAsset();
			if (track == null) {
				var music = providers.music();
				if (music == null || !music.available()) throw DomainException.unavailable();
				track = Studio.Asset.waiting(music.id(), null);
			}
			assets.add(track.retry());
		}
		requireDeliverablePhotos(job.script(), assets);
		boolean accepted = jobs.requestVideo(job, owner, assets);
		job = queries.load(id, owner);
		if (!accepted && job.status() != VIDEO_PENDING && job.status() != COMPLETE) {
			throw DomainException.conflict();
		}
		return new StudioDtos.Submission(queries.view(job), true);
	}

	public StudioDtos.View redo(UUID id, long owner, RedoRequest request) {
		var job = queries.load(id, owner);
		var versions = job.publishedRenderId() == null ? List.<Studio.Version>of() : jobs.versions(id);
		if (request.requestId().equals(job.renderId()) || versions.stream().anyMatch(v -> request.requestId().equals(v.id()))) {
			return queries.view(job);
		}
		var base = StudioQueries.published(job, versions);
		if (base == null || !Objects.equals(job.publishedRenderId(), request.published())
				|| !Objects.equals(job.renderId(), request.previousAttempt())
				|| (job.status() != COMPLETE && job.status() != VIDEO_FAILED)) {
			throw DomainException.conflict();
		}
		var media = providers.video();
		if (media == null || !media.available()) throw DomainException.unavailable();
		if (!media.id().equals(request.provider())) throw DomainException.conflict();
		ProviderMedia.check(destinations, job, base.script());
		ProviderMedia.checkImages(base.script());
		if (!Files.isRegularFile(files.video(id, base.mediaId())) || !queries.hasVersionPhotos(id, base)) {
			throw DomainException.processingFailed();
		}
		var assets = new ArrayList<Studio.Asset>();
		List<Integer> replaced;
		if (request.clipIndex() == null) {
			var segments = StudioRedo.full(base, media);
			replaced = IntStream.range(0, segments.size()).boxed().toList();
			for (var segment : segments) assets.add(Studio.Asset.waiting(media.id(), segment));
		} else {
			var clip = StudioRedo.clips(base, media).stream().filter(option -> option.index() == request.clipIndex())
					.findFirst().orElseThrow(DomainException::processingFailed);
			replaced = clip.segments();
			var previous = StudioRedo.videoAssets(base);
			for (int index = 0; index < previous.size(); index++) {
				var asset = previous.get(index);
				assets.add(replaced.contains(index) ? Studio.Asset.waiting(media.id(), asset.segment()) : asset);
			}
		}
		if (replaced.size() != request.requests() || replaced.isEmpty()) {
			throw DomainException.conflict();
		}
		var sound = base.assets().stream().filter(asset -> asset.segment() == null).findFirst();
		if (base.selection().audioMode() != Studio.AudioMode.SILENT) {
			if (base.audioUpload() != null) {
				if (!Files.isRegularFile(files.audio(id, base.audioUpload()))) {
					throw DomainException.processingFailed();
				}
			} else {
				assets.add(sound.orElseThrow(DomainException::processingFailed));
			}
		}
		try {
			for (var asset : assets) {
				if (asset.status() != Studio.AssetStatus.WAITING && !files.hasStoredAsset(id, asset)) {
					throw DomainException.processingFailed();
				}
			}
		} catch (IOException unavailable) {
			throw DomainException.processingFailed();
		}
		requireDeliverablePhotos(base.script(), assets);
		if (!jobs.requestReplacement(job, owner, request.requestId(), base, assets, replaced)) {
			job = queries.load(id, owner);
			if (!request.requestId().equals(job.renderId())) throw DomainException.conflict();
		}
		return queries.view(id, owner);
	}

	public StudioDtos.View publishVersion(UUID id, UUID version, long owner) {
		var job = queries.load(id, owner);
		var selected = queries.playback(job, version);
		if (!Files.isRegularFile(files.video(id, selected.mediaId()))) throw DomainException.missing();
		if (!version.equals(job.publishedRenderId()) && !jobs.publish(job, owner, version)) {
			throw DomainException.conflict();
		}
		return queries.view(id, owner);
	}

	public StudioDtos.View restoreMissingSubmission(UUID id, long owner, RecoveryRequest request) {
		var job = queries.load(id, owner);
		if (job.status() != VIDEO_UNCERTAIN || !request.providerConfirmedMissing()
				|| !java.util.Objects.equals(queries.view(job).videoRevision(), request.revision())) {
			throw DomainException.conflict();
		}
		var assets = job.assets().stream().map(asset -> asset.status() == Studio.AssetStatus.SUBMITTING
				? Studio.Asset.waiting(asset.provider(), asset.segment()) : asset).toList();
		if (!jobs.updateRenderState(job, owner, VIDEO_FAILED, job.selection(), job.audioUpload(), assets)) {
			throw DomainException.conflict();
		}
		return queries.view(id, owner);
	}

	public record Playback(Path path, Studio.Version version) {}

	public Playback video(UUID id, long owner, UUID version) {
		var job = queries.load(id, owner);
		var selected = queries.playback(job, version);
		return new Playback(files.video(id, selected.mediaId()), selected);
	}

	public String captions(UUID id, long owner, UUID version) {
		var job = queries.load(id, owner);
		var selected = queries.playback(job, version);
		var cuts = selected.sourceCuts();
		return StudioTimeline.captions(StudioTimeline.original(cuts).clips(), cuts);
	}

	public Path videoThumbnail(UUID id, long owner) {
		var source = video(id, owner, null).path();
		try {
			return files.videoThumbnail(source);
		} catch (IOException unavailable) {
			throw DomainException.missing();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	public Path thumbnail(UUID id, int index, long owner, UUID version) {
		var job = queries.load(id, owner);
		List<Studio.Asset> assets;
		if (version != null && version.equals(job.renderId())) {
			assets = job.assets().stream().filter(asset -> asset.segment() != null).toList();
		} else {
			var selected = queries.playback(job, version);
			assets = StudioRedo.videoAssets(selected);
		}
		if (index < 0 || index >= assets.size() || assets.get(index).status() != Studio.AssetStatus.READY
				|| assets.get(index).remoteId() == null || assets.get(index).contentHash() == null) {
			throw DomainException.missing();
		}
		try {
			return files.clipThumbnail(id, assets.get(index));
		} catch (IOException unavailable) {
			throw DomainException.missing();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	private void requireDeliverablePhotos(Studio.Script script, List<Studio.Asset> assets) {
		for (var asset : assets) {
			if (asset.segment() == null || asset.status() != Studio.AssetStatus.WAITING) continue;
			var media = providers.video(asset.provider());
			if (media != null && !media.canUseLocalPhotos() && asset.segment().shots().stream()
					.anyMatch(shot -> script.cuts().get(shot.cutIndex()).photo().origin() != null)) {
				throw new DomainException(DomainException.Reason.PROCESSING_FAILED, "Private reference delivery is unavailable");
			}
		}
	}
}
