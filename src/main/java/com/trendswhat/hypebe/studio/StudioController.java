package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import com.trendswhat.hypebe.auth.repository.Users;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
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

	private final StudioRepository jobs;
	private final Users users;
	private final ScriptGenerator writer;
	private final MediaGenerator media;
	private final MusicGenerator music;
	private final StudioFiles files;
	private final StudioReferences references;

	StudioController(StudioRepository jobs, Users users, ScriptGenerator writer, MediaGenerator media, MusicGenerator music,
			StudioFiles files, StudioReferences references) {
		this.jobs = jobs;
		this.users = users;
		this.writer = writer;
		this.media = media;
		this.music = music;
		this.files = files;
		this.references = references;
	}

	@GetMapping
	Studio.View view(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		return studioView(load(id, users.idForSubject(user.getSubject())));
	}

	@PostMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> script(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody Studio.Selection selection) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (job.status() == null || job.status() == SCRIPT_FAILED) {
			if (!writer.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			jobs.requestScript(id, owner, selection);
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
			var photo = place.equals(saved.place()) ? saved.photo() : null;
			var lyric = job.selection().audioMode() == Studio.AudioMode.VOCAL ? optionalText(change.lyric()) : null;
			boolean connected = index > 0 && Objects.requireNonNullElse(change.continuePrevious(), saved.continuePrevious());
			cuts.add(new Studio.Cut(change.title().strip(), place, change.scene().strip(), change.motion().strip(),
					lyric, photo, saved.startSecond(), saved.endSecond(), connected));
		}
		var musicStyle = job.selection().audioMode() == Studio.AudioMode.SILENT ? null : optionalText(edit.musicStyle());
		var script = references.resolve(id, new Studio.Script(edit.title().strip(), musicStyle, cuts));
		if (!jobs.updateScript(job, owner, script)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return studioView(load(id, owner));
	}

	@PostMapping(value = "/video", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> createVideo(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestBody VideoRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		if (!request.confirmed() || job.script() == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (request.revision() != null && !request.revision().equals(job.scriptRevision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		if (job.status() == REVIEW || job.status() == VIDEO_FAILED) {
			for (int index = 0; index < job.script().cuts().size(); index++) {
				var photo = job.script().cuts().get(index).photo();
				if (photo == null || !Files.isRegularFile(files.photo(id, index, photo))) {
					throw new ResponseStatusException(HttpStatus.CONFLICT);
				}
			}
			if (job.scriptEditable() && !references.complete(id, job.script())) {
				throw new ResponseStatusException(HttpStatus.CONFLICT);
			}
			if (!media.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			boolean needsMusic = job.audioUpload() == null && job.selection().audioMode() != Studio.AudioMode.SILENT;
			if (needsMusic && !music.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			if (needsMusic && job.selection().audioMode() == Studio.AudioMode.VOCAL
					&& job.script().cuts().stream().noneMatch(cut -> cut.lyric() != null && !cut.lyric().isBlank())) {
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
			}
			var assets = new ArrayList<Studio.Asset>();
			job.assets().stream().filter(asset -> asset.segment() != null).forEach(assets::add);
			if (assets.isEmpty()) {
				try {
					var segments = planSegments(job.script());
					for (var segment : segments) assets.add(Studio.Asset.waiting(media.id(), segment));
				} catch (IllegalArgumentException ex) {
					throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
				}
			}
			if (needsMusic) {
				assets.add(job.assets().stream().filter(asset -> asset.segment() == null).findFirst()
						.orElseGet(() -> Studio.Asset.waiting(music.id(), null)));
			}
			boolean accepted = jobs.requestVideo(job, owner, assets);
			job = load(id, owner);
			if (!accepted && (job.status() == REVIEW || job.status() == VIDEO_FAILED)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		return ResponseEntity.accepted().body(studioView(job));
	}

	@PutMapping(value = "/audio", consumes = {"audio/mpeg", MediaType.APPLICATION_OCTET_STREAM_VALUE})
	Studio.View uploadAudio(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, HttpServletRequest request) {
		var owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		requireReview(job);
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
		if (!jobs.updateAudio(job, owner, upload)) {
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
		requireReview(job);
		if (job.audioUpload() != null) {
			if (!jobs.updateAudio(job, owner, null)) throw new ResponseStatusException(HttpStatus.CONFLICT);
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

	private static void requireReview(Studio.Job job) {
		if (job.status() != REVIEW && job.status() != VIDEO_FAILED) throw new ResponseStatusException(HttpStatus.CONFLICT);
	}

	private static String optionalText(String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}

	@GetMapping("/photos/{index}")
	ResponseEntity<Resource> photo(@PathVariable UUID id, @PathVariable int index, @AuthenticationPrincipal OidcUser user) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (job.script() == null || index < 0 || index >= job.script().cuts().size()
				|| job.script().cuts().get(index).photo() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return file(files.photo(id, index, job.script().cuts().get(index).photo()), MediaType.IMAGE_JPEG);
	}

	@GetMapping("/video")
	ResponseEntity<Resource> video(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestParam(defaultValue = "false") boolean download) {
		if (load(id, users.idForSubject(user.getSubject())).status() != COMPLETE) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		var file = files.video(id);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var response = ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("video/mp4"));
		if (download) response.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("hype-" + id + ".mp4").build().toString());
		return response.body(new FileSystemResource(file));
	}

	@GetMapping(value = "/captions", produces = "text/vtt;charset=UTF-8")
	ResponseEntity<String> captions(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (job.status() != COMPLETE) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var captions = new StringBuilder("WEBVTT\n\n");
		var cuts = job.script().cuts();
		for (int index = 0; index < cuts.size(); index++) {
			var cut = cuts.get(index);
			var text = cut.lyric() == null || job.audioUpload() != null ? cut.scene() : cut.lyric();
			captions.append("00:00:%02d.000 --> 00:00:%02d.000\n".formatted(
					cut.startSecond(), cut.endSecond()));
			captions.append(org.springframework.web.util.HtmlUtils.htmlEscape(text.replaceAll("\\s+", " "))).append("\n\n");
		}
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.contentType(MediaType.parseMediaType("text/vtt;charset=UTF-8")).body(captions.toString());
	}

	private Studio.Job load(UUID id, long owner) {
		return jobs.find(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	private List<Studio.Segment> planSegments(Studio.Script script) {
		return SegmentPlanner.plan(script.cuts(), media.minimumSeconds(), media.maximumSeconds(),
				media.maximumReferences(), media.reusesImageReferences());
	}

	private Studio.View studioView(Studio.Job job) {
		var submitted = job.assets().stream().filter(asset -> asset.segment() != null).toList();
		Studio.VideoPlan plan = null;
		if (!submitted.isEmpty()) {
			boolean currentModel = submitted.stream().allMatch(asset -> media.id().equals(asset.provider()));
			var ready = (int) submitted.stream().filter(asset -> asset.status() == Studio.AssetStatus.READY).count();
			plan = new Studio.VideoPlan(submitted.stream().map(Studio.Asset::segment).toList(),
					submitted.stream().map(Studio.Asset::status).toList(), ready,
					currentModel ? media.maximumSeconds() : null, currentModel ? media.maximumReferences() : null);
		} else if (job.script() != null && job.script().cuts().stream().noneMatch(cut -> cut.photo() == null)) {
			try {
				plan = new Studio.VideoPlan(planSegments(job.script()), List.of(), 0, media.maximumSeconds(), media.maximumReferences());
			} catch (IllegalArgumentException ignored) {
				// The selected model cannot cover this timeline with its current limits.
			}
		}
		return job.view(plan);
	}

	private static ResponseEntity<Resource> file(java.nio.file.Path path, MediaType type) {
		if (!Files.isRegularFile(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).body(new FileSystemResource(path));
	}
}
