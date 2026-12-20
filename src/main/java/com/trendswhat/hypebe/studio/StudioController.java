package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.flow.service.TravelBrief;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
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
class StudioController {
	record VideoRequest(boolean confirmed, String revision) {}
	record RecoveryRequest(boolean providerConfirmedMissing, String revision) {}
	record PhotoChoiceRequest(@jakarta.validation.constraints.NotBlank String revision) {}
	record PhotoRetryRequest(@NotBlank String revision, boolean includeCards) {}
	record RedoRequest(@NotNull UUID requestId, UUID published, UUID previousAttempt, @NotBlank String provider,
			@Min(0) Integer clipIndex, @Min(1) int requests) {}

	private final StudioRepository jobs;
	private final Users users;
	private final FlowRepository flows;
	private final StudioProviders providers;
	private final StudioFiles files;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;

	StudioController(StudioRepository jobs, Users users, FlowRepository flows, StudioProviders providers,
			StudioFiles files, StudioReferences references, java.util.Optional<LocalStoryboards> local, TravelDestinations destinations) {
		this.destinations = destinations;
		this.local = local.orElse(null);
		this.jobs = jobs;
		this.users = users;
		this.flows = flows;
		this.providers = providers;
		this.files = files;
		this.references = references;
	}

	@GetMapping
	Studio.View view(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		return studioView(load(id, users.idForSubject(user.getSubject())));
	}

	ResponseEntity<Studio.View> script(UUID id, OidcUser user, Studio.Selection selection) {
		return script(id, user, selection, null);
	}

	private boolean openAiAvailable() {
		if (local == null || !local.lookupEnabled()) return false;
		var writer = providers.script("openai");
		return writer != null && writer.available();
	}

	@PostMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> script(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody Studio.Selection selection, @RequestParam(required = false) String writer) {
		// A stale tab requesting the old template (or omitting the provider) must not incur a charge.
		if (local != null ? !"openai".equals(writer) : writer != null)
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (job.status() == null || job.status() == SCRIPT_FAILED) {
			TravelBrief.checkDirection(selection.direction());
			destinations.require(job.prompt());
			if (local != null) {
				if (selection.audioMode() == Studio.AudioMode.VOCAL
						|| (selection.audioMode() == Studio.AudioMode.INSTRUMENTAL && !local.instrumentalAvailable()))
					throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
				if (!openAiAvailable()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			}
			var flow = flows.findByIdAndOwner(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
			var selected = selection.savedCard(flow.ideas());
			var route = local == null ? selected.itinerary() : LocalStoryboards.approvedRoute(selected, selection.itinerary());
			var verifiedSelection = new Studio.Selection(selection.kind(), selected.title(), selected.hook(),
					selection.audioMode(), route, selection.direction());
			var generator = local == null ? providers.script() : providers.script("openai");
			if (generator == null || !generator.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			switch (jobs.requestScript(id, owner, verifiedSelection, local == null ? generator.id() : Studio.LOCAL_OPENAI)) {
				case LIMIT_REACHED -> throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
				case MISSING -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
				default -> {
					// The same project request can be replayed without claiming another daily slot.
				}
			}
			job = load(id, owner);
		}
		return ResponseEntity.accepted().body(studioView(job));
	}

	@PutMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View editScript(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody Studio.ScriptEdit edit) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (!job.scriptEditable() || !edit.revision().equals(job.scriptRevision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		if (edit.cuts().size() != job.script().cuts().size()) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		var cuts = new ArrayList<Studio.Cut>();
		for (int index = 0; index < edit.cuts().size(); index++) {
			var change = edit.cuts().get(index);
			var saved = job.script().cuts().get(index);
			var place = change.place().strip();
			if (!place.equals(saved.place()) && !place.contains(saved.place())
					&& (change.scene().contains(saved.place()) || change.motion().contains(saved.place()))) {
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
			}
			var photo = place.equals(saved.place()) || (saved.photo() != null && saved.photo().origin() == Studio.PhotoOrigin.UPLOAD)
					? saved.photo() : null;
			var lyric = job.selection().audioMode() == Studio.AudioMode.VOCAL ? optionalText(change.lyric()) : null;
			boolean connected = index > 0 && Objects.requireNonNullElse(change.continuePrevious(), saved.continuePrevious());
			var cut = new Studio.Cut(change.title().strip(), place, change.scene().strip(), change.motion().strip(),
					lyric, photo, saved.startSecond(), saved.endSecond(), connected,
					place.equals(saved.place()) ? saved.placeEnglish() : null);
			if (connected && !saved.continuePrevious() && cut.continuesMotionFrom(cuts.getLast()))
				cut = cut.withPhoto(null);
			// Relight a newly directed scene, without changing a user's photo or charging on a simple retitle.
			if (local != null && local.lookupEnabled() && photo != null && !photo.pinned()
					&& (!saved.scene().equals(cut.scene()) || !saved.motion().equals(cut.motion()))
					&& ShotLight.forCut(cut).specified() && ShotLight.forCut(cut) != ShotLight.forCut(saved)) {
				cut = cut.withPhoto(null);
			}
			cuts.add(cut);
		}
		var musicStyle = job.selection().audioMode() == Studio.AudioMode.SILENT ? null : optionalText(edit.musicStyle());
		var updated = new Studio.Script(edit.title().strip(), musicStyle, cuts, job.script().destination());
		if (local == null) ProviderMedia.check(destinations, job.prompt(), updated);
		else if (job.selection().audioMode() == Studio.AudioMode.INSTRUMENTAL && !LocalMusic.supports(musicStyle))
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		var script = local == null ? references.resolve(id, updated) : local.resolve(id, updated);
		boolean pendingPhotos = needsPhotoWork(job, script);
		boolean saved = pendingPhotos ? jobs.updateScriptAndPrepare(job, owner, script) : jobs.updateScript(job, owner, script);
		if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return studioView(load(id, owner));
	}

	@PutMapping(value = "/script/order", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View reorderScript(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody Studio.ScriptOrder edit) {
		long owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (!job.scriptEditable() || !edit.revision().equals(job.scriptRevision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		Studio.Script script;
		try {
			script = job.script().reorder(edit.order()).clearDisconnectedPhotoReuse();
		} catch (IllegalArgumentException invalid) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		if (script.equals(job.script())) return studioView(job);
		if (local != null) script = local.resolve(id, script);
		boolean pendingPhotos = needsPhotoWork(job, script);
		boolean saved = pendingPhotos ? jobs.updateScriptAndPrepare(job, owner, script) : jobs.updateScript(job, owner, script);
		if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return studioView(load(id, owner));
	}

	@PostMapping(value = "/video", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> createVideo(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestBody VideoRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (!request.confirmed() || request.revision() == null || job.script() == null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		if (job.status() == VIDEO_PENDING || job.status() == COMPLETE) {
			return ResponseEntity.accepted().body(studioView(job));
		}
		if (job.status() != REVIEW && job.status() != VIDEO_FAILED) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var view = studioView(job);
		if (!request.revision().equals(view.videoRevision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		for (int index = 0; index < job.script().cuts().size(); index++) {
			var photo = job.script().cuts().get(index).photo();
			if (photo == null || !Files.isRegularFile(files.photo(id, index, photo))) {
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
				return ResponseEntity.accepted().body(studioView(load(id, owner)));
			}
			local.render(job, owner);
			return ResponseEntity.ok(studioView(load(id, owner)));
		}
		ProviderMedia.check(destinations, job.prompt(), job.script());
		ProviderMedia.checkImages(job.script());
		if (job.usesGeneratedMusic() && job.selection().audioMode() == Studio.AudioMode.VOCAL)
			ProviderMedia.project(job.script(), jobs.providerDraft(job.id()), true);
		if (job.scriptEditable() && !references.complete(id, job.script())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var assets = new ArrayList<>(videoAssetsForPlan(job).stream().map(Studio.Asset::retry).toList());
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
		job = load(id, owner);
		if (!accepted && job.status() != VIDEO_PENDING && job.status() != COMPLETE) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return ResponseEntity.accepted().body(studioView(job));
	}

	@PostMapping(value = "/video/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> redo(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody RedoRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		var versions = job.publishedRenderId() == null ? List.<Studio.Version>of() : jobs.versions(id);
		if (request.requestId().equals(job.renderId()) || versions.stream().anyMatch(v -> request.requestId().equals(v.id()))) {
			return ResponseEntity.accepted().body(studioView(job));
		}
		var base = published(job, versions);
		if (base == null || !Objects.equals(job.publishedRenderId(), request.published())
				|| !Objects.equals(job.renderId(), request.previousAttempt())
				|| (job.status() != COMPLETE && job.status() != VIDEO_FAILED)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var media = providers.video();
		if (media == null || !media.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		if (!media.id().equals(request.provider())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		ProviderMedia.check(destinations, job.prompt(), base.script());
		ProviderMedia.checkImages(base.script());
		if (!Files.isRegularFile(versionFile(id, base)) || !hasVersionPhotos(id, base)) {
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
			job = load(id, owner);
			if (!request.requestId().equals(job.renderId())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return ResponseEntity.accepted().body(studioView(load(id, owner)));
	}

	@PutMapping("/video/versions/{version}/publish")
	Studio.View publishVersion(@PathVariable UUID id, @PathVariable UUID version, @AuthenticationPrincipal OidcUser user) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		var selected = findVersion(job, version);
		if (!Files.isRegularFile(versionFile(id, selected))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		if (!version.equals(job.publishedRenderId()) && !jobs.publish(job, owner, version)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return studioView(load(id, owner));
	}

	@PostMapping(value = "/video/recover", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View restoreMissingSubmission(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestBody RecoveryRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (job.status() != VIDEO_UNCERTAIN || !request.providerConfirmedMissing()
				|| !java.util.Objects.equals(studioView(job).videoRevision(), request.revision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		var assets = job.assets().stream().map(asset -> asset.status() == Studio.AssetStatus.SUBMITTING
				? Studio.Asset.waiting(asset.provider(), asset.segment()) : asset).toList();
		if (!jobs.updateRenderState(job, owner, VIDEO_FAILED, job.selection(), job.audioUpload(), assets)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return studioView(load(id, owner));
	}

	@PutMapping(value = "/audio", consumes = {"audio/mpeg", MediaType.APPLICATION_OCTET_STREAM_VALUE})
	Studio.View uploadAudio(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, HttpServletRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		requireAudioReview(job);
		if (request.getContentLengthLong() > 20_000_000) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		String upload;
		try (var input = request.getInputStream()) {
			upload = files.saveAudio(id, input);
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
		if (!replaceAudio(job, owner, upload, false)) {
			files.removeAudio(id, upload);
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		files.removeAudio(id, job.audioUpload());
		return studioView(load(id, owner));
	}

	@DeleteMapping("/audio")
	Studio.View removeAudio(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		requireAudioReview(job);
		if (job.audioUpload() != null) {
			if (!replaceAudio(job, owner, null, false)) throw new ResponseStatusException(HttpStatus.CONFLICT);
			files.removeAudio(id, job.audioUpload());
		}
		return studioView(load(id, owner));
	}

	@GetMapping("/audio")
	ResponseEntity<Resource> uploadedAudio(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (job.audioUpload() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return file(files.audio(id, job.audioUpload()), MediaType.parseMediaType("audio/mpeg"));
	}

	@PostMapping(value = "/audio/silent", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View muteAudio(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		requireAudioReview(job);
		if (!replaceAudio(job, owner, null, true)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		files.removeAudio(id, job.audioUpload());
		return studioView(load(id, owner));
	}

	private boolean replaceAudio(Studio.Job job, long owner, String upload, boolean mute) {
		var selection = job.selection();
		if (mute) selection = selection.withoutScore();
		var assets = job.assets().stream()
				.filter(asset -> asset.segment() != null || (!mute && upload == null)).toList();
		var status = job.status() == VIDEO_UNCERTAIN ? VIDEO_FAILED : job.status();
		return jobs.updateRenderState(job, owner, status, selection, upload, assets);
	}

	private static void requireAudioReview(Studio.Job job) {
		if (!job.audioRecoverable()) throw new ResponseStatusException(HttpStatus.CONFLICT);
	}

	private static String optionalText(String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}

	@GetMapping("/photos/{index}")
	ResponseEntity<Resource> photo(@PathVariable UUID id, @PathVariable int index, @AuthenticationPrincipal OidcUser user) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (job.script() == null || index < 0 || index >= job.script().cuts().size()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		var photo = job.script().cuts().get(index).photo();
		if (photo == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var path = files.photo(id, index, photo);
		if (!Files.isRegularFile(path) && (local != null || !files.savePhoto(id, photo))) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		return file(path, MediaType.IMAGE_JPEG);
	}

	record PhotoMenu(List<StudioReferences.Choice> choices, String csrf, String timeOfDay,
			String alternativeId, boolean generationAvailable) {}

	@GetMapping(value = "/photos/{index}/choices", params = "quick=true")
	ResponseEntity<PhotoMenu> savedPhotoChoices(@PathVariable UUID id, @PathVariable int index,
			@AuthenticationPrincipal OidcUser user, CsrfToken csrf) {
		var job = editablePhoto(id, user, index);
		var generated = local == null ? null : references.generatedChoice(job, index);
		var choices = photoChoices(job, index, true, generated);
		var light = ShotLight.forCut(job.script().cuts().get(index));
		boolean enabled = local != null && local.lookupEnabled() && job.localPipeline()
				&& references.imageGenerationAvailable();
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PhotoMenu(
				choices, csrf.getToken(), light.label(), generated == null ? null : generated.id(), enabled));
	}

	@GetMapping("/photos/{index}/choices")
	List<StudioReferences.Choice> photoChoices(@PathVariable UUID id, @PathVariable int index,
			@AuthenticationPrincipal OidcUser user) {
		var job = editablePhoto(id, user, index);
		var generated = local == null ? null : references.generatedChoice(job, index);
		return photoChoices(job, index, false, generated);
	}

	private List<StudioReferences.Choice> photoChoices(Studio.Job job, int index, boolean quick,
			StudioReferences.Choice generated) {
		var cut = job.script().cuts().get(index);
		var light = ShotLight.forCut(cut);
		var options = new java.util.LinkedHashMap<String, StudioReferences.Choice>();
		try {
			if (local != null) {
				if (generated != null) options.put(generated.id(), generated);
				for (var item : local.choices(job, index)) {
					if (!item.photo().titleCard()) options.putIfAbsent(item.id(), item.forLight(light));
				}
				if (!local.lookupEnabled()) return List.copyOf(options.values());
				if (!quick) {
					try {
						destinations.require(job.prompt());
						destinations.place(cut.place());
					} catch (TravelDestinations.Required unregistered) {
						return List.copyOf(options.values());
					}
				}
			} else destinations.require(job.prompt());
			// Both GETs are read-only with respect to the project and never submit billable work.
			var candidates = quick ? references.cachedChoices(job, index) : references.choices(job, index);
			for (var item : candidates) {
				if (!item.photo().titleCard()) options.putIfAbsent(item.id(), item.forLight(light));
			}
			return List.copyOf(options.values());
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	private final java.util.Set<String> generatingPhotos = java.util.concurrent.ConcurrentHashMap.newKeySet();

	@PostMapping(value = "/photos/{index}/generate", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioReferences.Choice generatePhoto(@PathVariable UUID id, @PathVariable int index,
			@AuthenticationPrincipal OidcUser user, @Valid @RequestBody PhotoChoiceRequest request) {
		var job = editablePhoto(id, user, index);
		if (!job.scriptRevision().equals(request.revision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (local == null || !local.lookupEnabled() || !job.localPipeline())
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		var cut = job.script().cuts().get(index);
		// No place, model, prompt, endpoint or arbitrary reference may be specified by the requester.
		destinations.require(job.prompt());
		destinations.place(cut.place());
		if (job.script().cuts().size() > Studio.MAX_CUTS || !TravelBrief.allowed(cut.scene())
				|| !TravelBrief.allowed(cut.motion()) || !TravelBrief.allowed(cut.title()))
			throw new ProviderMedia.Unsupported();
		var active = id + "/" + index;
		if (!generatingPhotos.add(active)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		try {
			var cached = references.generatedChoice(job, index);
			if (cached != null) return cached;
			if (!references.imageGenerationAvailable()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			if (!jobs.reservePhotoChoice(job, users.idForSubject(user.getSubject())))
				throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
			var result = references.createChoice(job, index);
			if (result == null) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
			var current = editablePhoto(id, user, index);
			if (!request.revision().equals(current.scriptRevision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
			return result;
		} finally {
			generatingPhotos.remove(active);
		}
	}

	@GetMapping("/photos/{index}/choices/{choiceId}")
	ResponseEntity<Resource> photoChoicePreview(@PathVariable UUID id, @PathVariable int index,
			@PathVariable String choiceId, @AuthenticationPrincipal OidcUser user) {
		var job = editablePhoto(id, user, index);
		var choice = findChoice(job, index, choiceId);
		return file(files.photo(id, index, choice.photo()), MediaType.IMAGE_JPEG);
	}

	@PutMapping(value = "/photos/{index}/choices/{choiceId}", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View choosePhoto(@PathVariable UUID id, @PathVariable int index, @PathVariable String choiceId,
			@AuthenticationPrincipal OidcUser user, @Valid @RequestBody PhotoChoiceRequest request) {
		var job = editablePhoto(id, user, index);
		if (!job.scriptRevision().equals(request.revision())) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if ("previous".equals(choiceId)) {
			var previous = jobs.previousPhoto(job, index)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
			if (previous.titleCard()) throw new ResponseStatusException(HttpStatus.CONFLICT);
			var hash = files.photoFingerprint(id, index, previous);
			if (hash == null || (previous.contentHash() != null && !hash.equals(previous.contentHash()))) {
				throw new ResponseStatusException(HttpStatus.CONFLICT);
			}
			return replacePhoto(job, users.idForSubject(user.getSubject()), index, previous.withHash(hash));
		}
		var choice = findChoice(job, index, choiceId);
		if (!choice.photo().contentHash().equals(files.photoFingerprint(id, index, choice.photo()))) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return replacePhoto(job, users.idForSubject(user.getSubject()), index, choice.photo().picked());
	}

	@PutMapping(value = "/photos/{index}/upload", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE,
			MediaType.APPLICATION_OCTET_STREAM_VALUE})
	Studio.View uploadPhoto(@PathVariable UUID id, @PathVariable int index, @RequestParam String revision,
			@AuthenticationPrincipal OidcUser user, HttpServletRequest request) {
		var job = editablePhoto(id, user, index);
		if (!job.scriptRevision().equals(revision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (request.getContentLengthLong() > StudioFiles.MAX_PHOTO_BYTES) {
			throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		}
		Studio.Photo photo;
		try (var input = request.getInputStream()) {
			photo = files.saveLocalPhoto(id, input, Studio.PhotoOrigin.UPLOAD, null);
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		return replacePhoto(job, users.idForSubject(user.getSubject()), index, photo);
	}

	// Retitling a cut, uploading a different image or moving an existing gap should not
	// silently submit another paid request for a previously unsuccessful place.
	private boolean needsPhotoWork(Studio.Job job, Studio.Script updated) {
		// A different edit must not replay a paid request whose outcome is unknown.
		if (job.pendingImageDecision(updated)) return false;
		var previous = job.script();
		var gaps = new ArrayList<String>();
		if (local != null) {
			for (var cut : previous.cuts()) if (cut.photo() == null) gaps.add(cut.place());
		}
		for (var cut : updated.cuts()) {
			if (cut.photo() == null && !gaps.remove(cut.place())) return true;
		}
		return false;
	}

	@PostMapping(value = "/photos/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> retryPhotos(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody PhotoRetryRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (job.status() == SCRIPT_PENDING && job.script() != null) {
			return ResponseEntity.accepted().body(studioView(job));
		}
		if (!job.scriptEditable() || !job.scriptRevision().equals(request.revision()))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		var script = job.script();
		if (request.includeCards() && local != null) {
			// Old projects keep their original cards unless this action was requested on an editable copy.
			script = script.withCuts(script.cuts().stream().map(cut ->
					cut.photo() != null && cut.photo().url().startsWith("urn:hype:card:") ? cut.withPhoto(null) : cut).toList());
		}
		if (script.cuts().stream().allMatch(cut -> cut.photo() != null)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (local != null) {
			destinations.require(job.prompt());
			var resolved = local.resolve(id, script);
			boolean pending = resolved.cuts().stream().anyMatch(cut -> cut.photo() == null);
			boolean saved = pending ? jobs.updateScriptAndPrepare(job, owner, resolved) : jobs.updateScript(job, owner, resolved);
			if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
			var result = studioView(load(id, owner));
			return pending ? ResponseEntity.accepted().body(result) : ResponseEntity.ok(result);
		}
		ProviderMedia.check(destinations, job.prompt(), job.script());
		if (!jobs.queueReferenceRetry(job, owner)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return ResponseEntity.accepted().body(studioView(load(id, owner)));
	}

	@org.springframework.web.bind.annotation.ExceptionHandler(ProviderMedia.Unsupported.class)
	ResponseEntity<java.util.Map<String,String>> unsupportedProviderInput() {
		return ResponseEntity.unprocessableContent().body(java.util.Map.of("code", "TRAVEL_MEDIA_REQUIRED"));
	}

	private static final class DuplicateReference extends RuntimeException {
		final int number;
		DuplicateReference(int number) { this.number = number; }
	}

	@org.springframework.web.bind.annotation.ExceptionHandler(DuplicateReference.class)
	ResponseEntity<java.util.Map<String,Integer>> duplicateReference(DuplicateReference error) {
		return ResponseEntity.unprocessableContent().body(java.util.Map.of("duplicateCut", error.number));
	}

	private Studio.View replacePhoto(Studio.Job job, long owner, int index, Studio.Photo photo) {
		var cuts = new ArrayList<>(job.script().cuts());
		for (int other = 0; other < cuts.size(); other++) {
			var existing = cuts.get(other).photo();
			if (other != index && existing != null && (photo.url().equals(existing.url())
					|| photo.contentHash().equals(files.photoFingerprint(job.id(), other, existing)))) {
				throw new DuplicateReference(other + 1);
			}
		}
		cuts.set(index, cuts.get(index).withPhoto(photo));
		var script = job.script().withCuts(List.copyOf(cuts)).clearDisconnectedPhotoReuse();
		if (local != null) script = local.resolve(job.id(), script);
		boolean pendingPhotos = needsPhotoWork(job, script);
		boolean saved = jobs.replacePhoto(job, owner, script, index, pendingPhotos);
		if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return studioView(load(job.id(), owner));
	}

	private Studio.Job editablePhoto(UUID id, OidcUser user, int index) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (!job.scriptEditable()) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (index < 0 || index >= job.script().cuts().size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return job;
	}

	private StudioReferences.Choice findChoice(Studio.Job job, int index, String choiceId) {
		if (local == null) destinations.require(job.prompt());
		try {
			var generated = local == null ? null : references.generatedChoice(job, index);
			if (generated != null && generated.id().equals(choiceId)) return generated;
			var choice = local == null || local.lookupEnabled() ? references.choice(job, index, choiceId) : null;
			if (choice == null && local != null) {
				choice = local.choices(job, index).stream().filter(c -> c.id().equals(choiceId)).findFirst().orElse(null);
			}
			if (choice == null || choice.photo().titleCard()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
			return choice;
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	@GetMapping("/video")
	ResponseEntity<Resource> video(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestParam(defaultValue = "false") boolean download, @RequestParam(required = false) UUID version) {
		var job = load(id, users.idForSubject(user.getSubject()));
		var selected = version == null ? published(job) : findVersion(job, version);
		if (selected == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var file = versionFile(id, selected);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var response = ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("video/mp4"));
		if (download) response.header(HttpHeaders.CONTENT_DISPOSITION, StudioDownloads.original(id, selected));
		return response.body(new FileSystemResource(file));
	}

	@GetMapping(value = "/captions", produces = "text/vtt;charset=UTF-8")
	ResponseEntity<String> captions(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestParam(required = false) UUID version) {
		var job = load(id, users.idForSubject(user.getSubject()));
		var selected = version == null ? published(job) : findVersion(job, version);
		if (selected == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var cuts = StudioTimeline.sourceCuts(selected);
		var captions = StudioTimeline.captions(StudioTimeline.original(cuts).clips(), cuts);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.contentType(MediaType.parseMediaType("text/vtt;charset=UTF-8")).body(captions);
	}

	@GetMapping("/video/clips/{index}/thumbnail")
	ResponseEntity<Resource> thumbnail(@PathVariable UUID id, @PathVariable int index, @AuthenticationPrincipal OidcUser user,
			@RequestParam(required = false) UUID version) {
		var job = load(id, users.idForSubject(user.getSubject()));
		List<Studio.Asset> assets;
		if (version != null && version.equals(job.renderId())) {
			assets = job.assets().stream().filter(asset -> asset.segment() != null).toList();
		} else {
			var selected = version == null ? published(job) : findVersion(job, version);
			if (selected == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
			assets = StudioRedo.videoAssets(selected);
		}
		if (index < 0 || index >= assets.size() || assets.get(index).status() != Studio.AssetStatus.READY
				|| assets.get(index).remoteId() == null || assets.get(index).contentHash() == null) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		try {
			return file(files.clipThumbnail(id, assets.get(index)), MediaType.IMAGE_JPEG);
		} catch (IOException unavailable) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	private Studio.Job load(UUID id, long owner) {
		return jobs.find(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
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

	private Studio.Version findVersion(Studio.Job job, UUID version) {
		return jobs.findVersion(job.id(), version)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	private Studio.Version published(Studio.Job job) {
		var id = job.publishedRenderId();
		return id == null ? published(job, List.of()) : jobs.findVersion(job.id(), id).orElse(null);
	}

	private static Studio.Version published(Studio.Job job, List<Studio.Version> versions) {
		if (job.publishedRenderId() == null) {
			if (job.status() != COMPLETE || job.script() == null) return null;
			return new Studio.Version(null, true, job.selection(), job.script(), job.assets(), job.audioUpload(), List.of());
		}
		return versions.stream().filter(version -> job.publishedRenderId().equals(version.id())).findFirst().orElse(null);
	}

	private java.nio.file.Path versionFile(UUID flow, Studio.Version version) {
		return files.video(flow, version.legacy() ? null : version.id());
	}

	private boolean hasVersionPhotos(UUID flow, Studio.Version version) {
		var cuts = version.script().cuts();
		return IntStream.range(0, cuts.size()).allMatch(index -> cuts.get(index).photo() != null
				&& Files.isRegularFile(files.photo(flow, index, cuts.get(index).photo())));
	}

	private Studio.Renders renders(Studio.Job job) {
		if (job.status() != COMPLETE && job.publishedRenderId() == null) return null;
		var versions = job.publishedRenderId() == null ? List.<Studio.Version>of() : jobs.versions(job.id());
		var base = published(job, versions);
		var media = providers.video();
		Studio.RedoPlan plan = null;
		if (base != null && media != null && hasVersionPhotos(job.id(), base)) {
			var full = StudioRedo.full(base, media);
			plan = new Studio.RedoPlan(media.id(), media.available(), full.isEmpty() ? null : full.size(),
					Studio.VideoWork.of(full, media), StudioRedo.clips(base, media));
		}
		return new Studio.Renders(job.publishedRenderId(), job.renderId(), job.replacedSegments(),
				versions.stream().map(Studio.Version::view).toList(), plan);
	}

	private Studio.View studioView(Studio.Job raw) {
		var job = local != null && raw.publishedRenderId() != null ? local.source(raw) : raw;
		var submitted = videoAssetsForPlan(job);
		var media = submitted.isEmpty() ? providers.video() : providers.video(submitted.getFirst().provider());
		var track = job.audioAsset();
		var music = track == null ? providers.music() : providers.music(track.provider());
		var musicId = track == null ? music == null ? null : music.id() : track.provider();
		var newAudio = local == null && job.usesGeneratedMusic() && (track == null || track.needsSubmission())
				? new Studio.AudioWork(musicId, music == null ? null : music.estimateUsd(Studio.TOTAL_SECONDS))
				: null;
		Studio.VideoPlan plan = null;
		if (!submitted.isEmpty()) {
			int ready = (int) submitted.stream().filter(asset -> asset.status() == Studio.AssetStatus.READY).count();
			var segments = submitted.stream().map(Studio.Asset::segment).toList();
			plan = new Studio.VideoPlan(segments,
					submitted.stream().map(Studio.Asset::status).toList(),
					submitted.stream().map(asset -> asset.status() == Studio.AssetStatus.READY ? Integer.valueOf(100) : asset.progress()).toList(),
					ready,
					media == null ? null : media.maximumSeconds(), media == null ? null : media.maximumReferences(),
					continuityBreaks(job.script(), segments),
					Studio.VideoWork.of(submitted.stream().filter(Studio.Asset::needsSubmission).map(Studio.Asset::segment).toList(), media),
					submitted.getFirst().provider(), newAudio);
		} else if (local != null && job.script() != null && job.selection() != null
				&& (job.status() == REVIEW || job.status() == VIDEO_PENDING || job.status() == VIDEO_FAILED)
				&& job.script().cuts().stream().noneMatch(cut -> cut.photo() == null)) {
			var cuts = job.script().cuts();
			var segments = IntStream.range(0, cuts.size()).mapToObj(index -> {
				var cut = cuts.get(index);
				return new Studio.Segment(cut.startSecond(), cut.endSecond(), cut.endSecond() - cut.startSecond(),
						List.of(new Studio.Shot(index, cut.startSecond(), cut.endSecond())));
			}).toList();
			newAudio = job.usesGeneratedMusic() ? new Studio.AudioWork("ace-step-local", java.math.BigDecimal.ZERO) : null;
			plan = new Studio.VideoPlan(segments, List.of(), List.of(), 0, null, null, List.of(),
					new Studio.VideoWork(Studio.TOTAL_SECONDS, java.math.BigDecimal.ZERO), "local-photo", newAudio);
		} else if (media != null && job.script() != null && job.script().cuts().stream().noneMatch(cut -> cut.photo() == null)) {
			try {
				var segments = SegmentPlanner.plan(job.script().cuts(), media.minimumSeconds(), media.maximumSeconds(),
						media.maximumReferences(), media.reusesImageReferences());
				plan = new Studio.VideoPlan(segments, List.of(), List.of(), 0, media.maximumSeconds(),
						media.maximumReferences(), continuityBreaks(job.script(), segments),
						Studio.VideoWork.of(segments, media), media.id(), newAudio);
			} catch (IllegalArgumentException ignored) {
				// The selected model cannot cover this timeline with its current limits.
			}
		}
		String revision = job.script() == null ? null : Studio.digest(("%s\n%s\n%s\n%s\n%s\n%s\n%s\n%s".formatted(
				job.scriptRevision(), job.selection().audioMode(), job.audioUpload(), plan == null ? null : plan.provider(), newAudio,
				plan == null ? "" : plan.segments(), plan == null ? "" : plan.plannedSubmissions(),
				plan == null ? "" : plan.newWork())).getBytes(StandardCharsets.UTF_8));
		var creation = local == null ? null : new Studio.Creation(openAiAvailable(), local.instrumentalAvailable(), false,
				Studio.LOCAL_OPENAI.equals(job.scriptProvider()) ? "openai" : job.localPipeline() ? "local" : null);
		return job.view(plan, revision, renders(job), local != null || (media != null && media.canUseLocalPhotos()),
				local != null, creation);
	}

	private List<Studio.Asset> videoAssetsForPlan(Studio.Job job) {
		var assets = job.assets().stream().filter(asset -> asset.segment() != null).toList();
		var selected = providers.video();
		if (job.status() == VIDEO_FAILED && job.publishedRenderId() == null && selected != null
				&& assets.stream().anyMatch(asset -> !selected.id().equals(asset.provider()))) {
			return List.of();
		}
		return assets;
	}

	private static List<Integer> continuityBreaks(Studio.Script script, List<Studio.Segment> segments) {
		return segments.stream().skip(1).map(Studio.Segment::startSecond).filter(second ->
				StudioRedo.linkedAt(script.cuts(), second)).toList();
	}

	private static ResponseEntity<Resource> file(java.nio.file.Path path, MediaType type) {
		if (!Files.isRegularFile(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).body(new FileSystemResource(path));
	}
}
