package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/flows/{id}/studio/timeline")
class StudioTimelineController {
	record Preview(String id) {}
	private static final MediaType MP4 = MediaType.parseMediaType("video/mp4");
	private final StudioRepository jobs;
	private final StudioTimelineRepository timelines;
	private final StudioVisualRepository visuals;
	private final Users users;
	private final StudioFiles files;
	private final StudioTranscodeSlots ffmpeg;
	private final Semaphore stills = new Semaphore(1, true);

	StudioTimelineController(StudioRepository jobs, StudioTimelineRepository timelines, StudioVisualRepository visuals,
			Users users, StudioFiles files, StudioTranscodeSlots ffmpeg) {
		this.jobs = jobs;
		this.timelines = timelines;
		this.visuals = visuals;
		this.users = users;
		this.files = files;
		this.ffmpeg = ffmpeg;
	}

	@GetMapping
	StudioTimeline.View view(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			@AuthenticationPrincipal OidcUser user) {
		var source = sourceForEditor(id, version, users.idForSubject(user.getSubject()));
		var cuts = StudioTimeline.sourceCuts(source);
		var original = StudioTimeline.original(cuts);
		if (!StudioTimeline.validClips(original.clips(), cuts.size())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return new StudioTimeline.View(cuts, original, timelines.arrangement(id, StudioTimeline.sourceKey(source), original));
	}

	@PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioTimeline.Arrangement save(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			@AuthenticationPrincipal OidcUser user, @Valid @RequestBody StudioTimeline.Arrangement edit) {
		long owner = users.idForSubject(user.getSubject());
		var source = sourceForEditor(id, version, owner);
		var cuts = StudioTimeline.sourceCuts(source);
		var original = StudioTimeline.original(cuts);
		if (!StudioTimeline.validClips(original.clips(), cuts.size())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		try {
			var normalized = StudioTimeline.normalize(edit, cuts.size());
			visuals.check(id, normalized);
			return timelines.save(id, owner, StudioTimeline.sourceKey(source), original, normalized)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
		} catch (IllegalArgumentException invalid) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
	}

	@PostMapping(value = "/previews", consumes = MediaType.APPLICATION_JSON_VALUE)
	Preview preview(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			@AuthenticationPrincipal OidcUser user, @Valid @RequestBody StudioTimeline.Arrangement edit) {
		var source = sourceForEditor(id, version, users.idForSubject(user.getSubject()));
		var changes = StudioTimeline.sourceCuts(source);
		StudioTimeline.Arrangement normalized;
		Map<UUID, StudioVisual.Asset> assets;
		try {
			normalized = StudioTimeline.normalize(edit, changes.size());
			assets = visuals.check(id, normalized);
		} catch (IllegalArgumentException invalid) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		if (!StudioTimeline.needsRender(normalized)) return new Preview(null);
		if (!ffmpeg.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			var path = files.renderEditorPicture(id, source, normalized, assets);
			var filename = path.getFileName().toString();
			return new Preview(filename.substring("editor-picture-".length(), filename.length() - ".mp4".length()));
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			ffmpeg.release();
		}
	}

	@GetMapping("/previews/{preview}")
	ResponseEntity<Resource> previewFile(@PathVariable UUID id, @PathVariable String preview,
			@AuthenticationPrincipal OidcUser user) {
		if (!preview.matches("[0-9a-f]{64}")
				|| jobs.find(id, users.idForSubject(user.getSubject())).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		var file = files.editorPicture(id, preview);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MP4).body(new FileSystemResource(file));
	}

	@GetMapping("/scene-changes")
	List<Integer> sceneChanges(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			@AuthenticationPrincipal OidcUser user) {
		var source = sourceForEditor(id, version, users.idForSubject(user.getSubject()));
		if (!ffmpeg.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			return files.editorSceneChanges(files.video(id, source.legacy() ? null : source.id()));
		} catch (IOException | NumberFormatException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			ffmpeg.release();
		}
	}

	@GetMapping("/references/{cut}")
	ResponseEntity<Resource> photo(@PathVariable UUID id, @PathVariable int cut, @RequestParam(required = false) UUID version,
			@AuthenticationPrincipal OidcUser user) {
		var source = sourceForEditor(id, version, users.idForSubject(user.getSubject()));
		if (cut < 0 || cut >= source.script().cuts().size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var photo = source.script().cuts().get(cut).photo();
		if (photo == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var reference = files.photo(id, cut, photo);
		if (!Files.isRegularFile(reference)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
				.body(new FileSystemResource(reference));
	}

	@GetMapping("/frames/{frame}")
	ResponseEntity<Resource> frame(@PathVariable UUID id, @PathVariable int frame, @RequestParam(required = false) UUID version,
			@AuthenticationPrincipal OidcUser user) {
		if (frame < 0 || frame >= StudioAudio.TOTAL_FRAMES) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var source = sourceForEditor(id, version, users.idForSubject(user.getSubject()));
		var picture = files.video(id, source.legacy() ? null : source.id());
		try {
			var still = files.editorFrame(picture, frame);
			if (!Files.isRegularFile(still)) {
				// A previous editor tab can still be finishing a thumbnail when the next one opens.
				if (!stills.tryAcquire(1200, TimeUnit.MILLISECONDS)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
				try {
					files.extractEditorFrame(picture, frame, still);
				} finally {
					stills.release();
				}
			}
			return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
					.body(new FileSystemResource(still));
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}

	private Studio.Version sourceForEditor(UUID id, UUID version, long owner) {
		var job = jobs.find(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var source = pictureSource(jobs, job, version);
		if (!Files.isRegularFile(files.video(id, source.legacy() ? null : source.id()))) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		return source;
	}

	static Studio.Version pictureSource(StudioRepository jobs, Studio.Job job, UUID version) {
		if (version != null) {
			return jobs.findVersion(job.id(), version).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		}
		if (job.status() != Studio.Status.COMPLETE || job.publishedRenderId() != null || job.script() == null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return new Studio.Version(null, true, job.selection(), job.script(), job.assets(), job.audioUpload(), List.of());
	}

}
