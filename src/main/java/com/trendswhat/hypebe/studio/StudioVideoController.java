package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.service.TravelDestinations;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.Studio.Status.*;

@RestController
@RequestMapping("/api/flows/{id}/studio")
class StudioVideoController {
	private final StudioRepository jobs;
	private final Users users;
	private final StudioProviders providers;
	private final StudioFiles files;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;
	private final StudioQueries queries;

	StudioVideoController(StudioRepository jobs, Users users, StudioProviders providers,
			StudioFiles files, StudioReferences references, Optional<LocalStoryboards> local,
			TravelDestinations destinations, StudioQueries queries) {
		this.jobs = jobs;
		this.users = users;
		this.providers = providers;
		this.files = files;
		this.references = references;
		this.local = local.orElse(null);
		this.destinations = destinations;
		this.queries = queries;
	}

	record VideoRequest(boolean confirmed, String revision) {}
	record RecoveryRequest(boolean providerConfirmedMissing, String revision) {}
	record RedoRequest(@NotNull UUID requestId, UUID published, UUID previousAttempt, @NotBlank String provider,
			@Min(0) Integer clipIndex, @Min(1) int requests) {}

	@GetMapping
	Studio.View view(@PathVariable UUID id, Principal user) {
		return queries.view(id, users.idForSubject(user.getName()));
	}

	@PostMapping(value = "/video", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> createVideo(@PathVariable UUID id, Principal user,
			@RequestBody VideoRequest request) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		if (!request.confirmed() || request.revision() == null || job.script() == null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		if (job.status() == VIDEO_PENDING || job.status() == COMPLETE) {
			return ResponseEntity.accepted().body(queries.view(job));
		}
		if (job.status() != REVIEW && job.status() != VIDEO_FAILED) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var view = queries.view(job);
		if (!request.revision().equals(view.videoRevision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		for (int index = 0; index < job.script().cuts().size(); index++) {
			var photo = job.script().cuts().get(index).photo();
			if (photo == null || !Files.isRegularFile(files.photo(id, photo))) {
				throw new ResponseStatusException(HttpStatus.CONFLICT);
			}
		}
		if (local != null) {
			if (job.renderId() != null || job.publishedRenderId() != null)
				throw new ResponseStatusException(HttpStatus.CONFLICT);
			if (job.usesGeneratedMusic()) {
				destinations.require(job.prompt());
				if (job.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL || !local.instrumentalAvailable())
					throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			}
			if (job.localPipeline()) {
				if (!jobs.requestVideo(job, owner, List.of())) throw new ResponseStatusException(HttpStatus.CONFLICT);
				return ResponseEntity.accepted().body(queries.view(id, owner));
			}
			local.render(job, owner);
			return ResponseEntity.ok(queries.view(id, owner));
		}
		ProviderMedia.check(destinations, job, job.script());
		ProviderMedia.checkImages(job.script());
		if (job.usesGeneratedMusic() && job.selection().audioMode() == Studio.AudioMode.VOCAL)
			ProviderMedia.project(job.script(), jobs.providerDraft(job.id()), true, job.general());
		if (job.scriptEditable() && !references.complete(id, job.script())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var assets = new ArrayList<>(queries.videoAssetsForPlan(job).stream().map(Studio.Asset::retry).toList());
		if (assets.isEmpty()) {
			var media = providers.video();
			if (media == null || !media.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			if (view.videoPlan() == null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
			for (var segment : view.videoPlan().segments()) assets.add(Studio.Asset.waiting(media.id(), segment));
		}
		if (job.usesGeneratedMusic()) {
			var track = job.audioAsset();
			if (track == null) {
				var music = providers.music();
				if (music == null || !music.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
				track = Studio.Asset.waiting(music.id(), null);
			}
			assets.add(track.retry());
		}
		requireDeliverablePhotos(job.script(), assets);
		boolean accepted = jobs.requestVideo(job, owner, assets);
		job = queries.load(id, owner);
		if (!accepted && job.status() != VIDEO_PENDING && job.status() != COMPLETE) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return ResponseEntity.accepted().body(queries.view(job));
	}

	@PostMapping(value = "/video/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> redo(@PathVariable UUID id, Principal user,
			@Valid @RequestBody RedoRequest request) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		var versions = job.publishedRenderId() == null ? List.<Studio.Version>of() : jobs.versions(id);
		if (request.requestId().equals(job.renderId()) || versions.stream().anyMatch(v -> request.requestId().equals(v.id()))) {
			return ResponseEntity.accepted().body(queries.view(job));
		}
		var base = StudioQueries.published(job, versions);
		if (base == null || !Objects.equals(job.publishedRenderId(), request.published())
				|| !Objects.equals(job.renderId(), request.previousAttempt())
				|| (job.status() != COMPLETE && job.status() != VIDEO_FAILED)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var media = providers.video();
		if (media == null || !media.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		if (!media.id().equals(request.provider())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		ProviderMedia.check(destinations, job, base.script());
		ProviderMedia.checkImages(base.script());
		if (!Files.isRegularFile(files.video(id, base.mediaId())) || !queries.hasVersionPhotos(id, base)) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		var assets = new ArrayList<Studio.Asset>();
		List<Integer> replaced;
		if (request.clipIndex() == null) {
			var segments = StudioRedo.full(base, media);
			replaced = IntStream.range(0, segments.size()).boxed().toList();
			for (var segment : segments) assets.add(Studio.Asset.waiting(media.id(), segment));
		} else {
			var clip = StudioRedo.clips(base, media).stream().filter(option -> option.index() == request.clipIndex())
					.findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT));
			replaced = clip.segments();
			var previous = StudioRedo.videoAssets(base);
			for (int index = 0; index < previous.size(); index++) {
				var asset = previous.get(index);
				assets.add(replaced.contains(index) ? Studio.Asset.waiting(media.id(), asset.segment()) : asset);
			}
		}
		if (replaced.size() != request.requests() || replaced.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var sound = base.assets().stream().filter(asset -> asset.segment() == null).findFirst();
		if (base.selection().audioMode() != Studio.AudioMode.SILENT) {
			if (base.audioUpload() != null) {
				if (!Files.isRegularFile(files.audio(id, base.audioUpload()))) {
					throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
				}
			} else {
				assets.add(sound.orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT)));
			}
		}
		try {
			for (var asset : assets) {
				if (asset.status() != Studio.AssetStatus.WAITING && !files.hasStoredAsset(id, asset)) {
					throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
				}
			}
		} catch (IOException unavailable) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		requireDeliverablePhotos(base.script(), assets);
		if (!jobs.requestReplacement(job, owner, request.requestId(), base, assets, replaced)) {
			job = queries.load(id, owner);
			if (!request.requestId().equals(job.renderId())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return ResponseEntity.accepted().body(queries.view(id, owner));
	}

	@PutMapping("/video/versions/{version}/publish")
	Studio.View publishVersion(@PathVariable UUID id, @PathVariable UUID version, Principal user) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		var selected = queries.playback(job, version);
		if (!Files.isRegularFile(files.video(id, selected.mediaId()))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		if (!version.equals(job.publishedRenderId()) && !jobs.publish(job, owner, version)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return queries.view(id, owner);
	}

	@PostMapping(value = "/video/recover", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View restoreMissingSubmission(@PathVariable UUID id, Principal user,
			@RequestBody RecoveryRequest request) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		if (job.status() != VIDEO_UNCERTAIN || !request.providerConfirmedMissing()
				|| !java.util.Objects.equals(queries.view(job).videoRevision(), request.revision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var assets = job.assets().stream().map(asset -> asset.status() == Studio.AssetStatus.SUBMITTING
				? Studio.Asset.waiting(asset.provider(), asset.segment()) : asset).toList();
		if (!jobs.updateRenderState(job, owner, VIDEO_FAILED, job.selection(), job.audioUpload(), assets)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return queries.view(id, owner);
	}

	@GetMapping("/video")
	ResponseEntity<Resource> video(@PathVariable UUID id, Principal user,
			@RequestParam(defaultValue = "false") boolean download, @RequestParam(required = false) UUID version) {
		var job = queries.load(id, users.idForSubject(user.getName()));
		var selected = queries.playback(job, version);
		var file = files.video(id, selected.mediaId());
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var response = ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("video/mp4"));
		if (download) response.header(HttpHeaders.CONTENT_DISPOSITION, StudioDownloads.original(id, selected));
		return response.body(new FileSystemResource(file));
	}

	@GetMapping(value = "/captions", produces = "text/vtt;charset=UTF-8")
	ResponseEntity<String> captions(@PathVariable UUID id, Principal user,
			@RequestParam(required = false) UUID version) {
		var job = queries.load(id, users.idForSubject(user.getName()));
		var selected = queries.playback(job, version);
		var cuts = StudioTimeline.sourceCuts(selected);
		var captions = StudioTimeline.captions(StudioTimeline.original(cuts).clips(), cuts);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.contentType(MediaType.parseMediaType("text/vtt;charset=UTF-8")).body(captions);
	}

	@GetMapping("/video/clips/{index}/thumbnail")
	ResponseEntity<Resource> thumbnail(@PathVariable UUID id, @PathVariable int index, Principal user,
			@RequestParam(required = false) UUID version) {
		var job = queries.load(id, users.idForSubject(user.getName()));
		List<Studio.Asset> assets;
		if (version != null && version.equals(job.renderId())) {
			assets = job.assets().stream().filter(asset -> asset.segment() != null).toList();
		} else {
			var selected = queries.playback(job, version);
			assets = StudioRedo.videoAssets(selected);
		}
		if (index < 0 || index >= assets.size() || assets.get(index).status() != Studio.AssetStatus.READY
				|| assets.get(index).remoteId() == null || assets.get(index).contentHash() == null) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		try {
			return StudioResources.file(files.clipThumbnail(id, assets.get(index)), MediaType.IMAGE_JPEG);
		} catch (IOException unavailable) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	private void requireDeliverablePhotos(Studio.Script script, List<Studio.Asset> assets) {
		for (var asset : assets) {
			if (asset.segment() == null || asset.status() != Studio.AssetStatus.WAITING) continue;
			var media = providers.video(asset.provider());
			if (media != null && !media.canUseLocalPhotos() && asset.segment().shots().stream()
					.anyMatch(shot -> script.cuts().get(shot.cutIndex()).photo().origin() != null)) {
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Private reference delivery is unavailable");
			}
		}
	}
}
