package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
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
@RequestMapping("/api/flows/{id}/studio/audio-edit")
class StudioAudioController {
	record ExportRequest(@Min(0) long revision, UUID pictureVersion, @Min(0) Long timelineRevision, Boolean burnCaptions,
			EditorResolution resolution) {}
	record Export(String id, boolean captions, String version, EditorResolution resolution) {}

	private final StudioRepository jobs;
	private final StudioAudioRepository audio;
	private final StudioTimelineRepository timelines;
	private final StudioVisualRepository visuals;
	private final Users users;
	private final StudioFiles files;
	private final StudioTranscodeSlots ffmpeg;
	private final Optional<LocalExportHistory> history;

	StudioAudioController(StudioRepository jobs, StudioAudioRepository audio, StudioTimelineRepository timelines,
			StudioVisualRepository visuals, Users users, StudioFiles files, StudioTranscodeSlots ffmpeg, Optional<LocalExportHistory> history) {
		this.jobs = jobs;
		this.audio = audio;
		this.timelines = timelines;
		this.visuals = visuals;
		this.users = users;
		this.files = files;
		this.ffmpeg = ffmpeg;
		this.history = history;
	}

	@GetMapping
	StudioAudio.View view(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		load(id, users.idForSubject(user.getSubject()));
		return new StudioAudio.View(audio.arrangement(id), audio.media(id));
	}

	@PostMapping(value = "/media", consumes = {MediaType.APPLICATION_OCTET_STREAM_VALUE, "audio/mpeg", "audio/wav"})
	ResponseEntity<StudioAudio.Media> upload(@PathVariable UUID id, @RequestParam String name,
			@AuthenticationPrincipal OidcUser user, HttpServletRequest request) {
		long owner = users.idForSubject(user.getSubject());
		load(id, owner);
		if (request.getContentLengthLong() > StudioAudio.MAX_UPLOAD_BYTES) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		String label = name.replaceAll("[\\p{Cntrl}]", "").strip();
		if (label.isEmpty() || label.length() > 160) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		if (audio.media(id).size() >= StudioAudio.MAX_ASSETS) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (!ffmpeg.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try (var input = request.getInputStream()) {
			var media = files.saveEditorAudio(id, label, input);
			boolean stored = false;
			try {
				stored = audio.add(id, owner, media);
				if (!stored) throw new ResponseStatusException(HttpStatus.CONFLICT);
				return ResponseEntity.status(HttpStatus.CREATED).body(media);
			} finally {
				if (!stored) Files.deleteIfExists(files.editorAudio(id, media.id()));
			}
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			ffmpeg.release();
		}
	}

	@GetMapping("/media/{media}")
	ResponseEntity<Resource> media(@PathVariable UUID id, @PathVariable UUID media, @AuthenticationPrincipal OidcUser user) {
		load(id, users.idForSubject(user.getSubject()));
		if (audio.media(id).stream().noneMatch(asset -> asset.id().equals(media))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var source = files.editorAudio(id, media);
		if (!Files.isRegularFile(source)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("audio/wav"))
				.body(new FileSystemResource(source));
	}

	@GetMapping("/media/{media}/waveform")
	List<Integer> waveform(@PathVariable UUID id, @PathVariable UUID media, @AuthenticationPrincipal OidcUser user) {
		load(id, users.idForSubject(user.getSubject()));
		var asset = audio.media(id).stream().filter(item -> item.id().equals(media)).findFirst()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		try {
			return files.audioWaveform(id, asset);
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
	}

	@PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioAudio.Arrangement save(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@Valid @RequestBody StudioAudio.Arrangement edit) {
		long owner = users.idForSubject(user.getSubject());
		load(id, owner);
		var clips = sortedPlacements(edit.clips(), audio.media(id));
		return audio.save(id, owner, new StudioAudio.Arrangement(edit.revision(), edit.keepOriginal(), clips))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
	}

	static List<StudioAudio.Clip> sortedPlacements(List<StudioAudio.Clip> clips, List<StudioAudio.Media> media) {
		var sources = media.stream().collect(Collectors.toMap(StudioAudio.Media::id, Function.identity()));
		var ordered = clips.stream().sorted(Comparator.comparingInt(StudioAudio.Clip::startFrame)).toList();
		var ids = new HashSet<UUID>();
		var previousEnd = new int[StudioAudio.TRACKS];
		for (var clip : ordered) {
			var source = sources.get(clip.mediaId());
			var track = clip.trackIndex();
			if (source == null || !ids.add(clip.id()) || track < 0 || track >= previousEnd.length
					|| clip.startFrame() < previousEnd[track] || clip.fadeIn() + clip.fadeOut() > clip.durationFrames()
					|| clip.endFrame() > StudioAudio.TOTAL_FRAMES || clip.sourceInFrame() + clip.durationFrames() > source.durationFrames()) {
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
			}
			previousEnd[track] = clip.endFrame();
		}
		return ordered;
	}

	@PostMapping(value = "/exports", consumes = MediaType.APPLICATION_JSON_VALUE)
	Export export(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @Valid @RequestBody ExportRequest request) {
		long owner = users.idForSubject(user.getSubject());
		var job = load(id, owner);
		var edit = audio.arrangement(id);
		if (edit.revision() != request.revision()) throw new ResponseStatusException(HttpStatus.CONFLICT);
		var source = StudioTimelineController.pictureSource(jobs, job, request.pictureVersion());
		var picture = files.video(id, source.legacy() ? null : source.id());
		if (!Files.isRegularFile(picture)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var timeline = request.timelineRevision() == null ? null : exportTimeline(id, source, request.timelineRevision());
		if (!ffmpeg.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			var resolution = EditorResolution.orHD(request.resolution());
			if (timeline == null) {
				if (resolution == EditorResolution.FHD) {
					var original = StudioTimeline.original(StudioTimeline.sourceCuts(source));
					picture = files.renderEditorPicture(id, source, original, java.util.Map.of(), List.of(), resolution);
				}
				return new Export(files.mixEditorAudio(id, picture, edit, resolution), false, null, resolution);
			}
			var cues = StudioTimeline.captionCues(timeline, StudioTimeline.sourceCuts(source));
			boolean burn = !Boolean.FALSE.equals(request.burnCaptions());
			boolean combine = burn && !cues.isEmpty() && (resolution == EditorResolution.FHD || StudioTimeline.needsRender(timeline));
			var sequence = files.renderEditorPicture(id, source, timeline, visuals.check(id, timeline),
					combine ? cues : List.of(), resolution);
			var mixed = files.mixEditorAudio(id, sequence, edit, resolution);
			var output = cues.isEmpty() ? mixed : files.bindEditorCaptions(id, mixed, cues, burn && !combine);
			var version = history.isEmpty() ? null : history.get().remember(id, owner, source, timeline, edit,
					output, !cues.isEmpty(), burn, resolution);
			return new Export(output, !cues.isEmpty(), version, resolution);
		} catch (IOException | IllegalArgumentException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			ffmpeg.release();
		}
	}

	private StudioTimeline.Arrangement exportTimeline(UUID id, Studio.Version source, long revision) {
		var cuts = StudioTimeline.sourceCuts(source);
		var timeline = timelines.arrangement(id, StudioTimeline.sourceKey(source), StudioTimeline.original(cuts));
		if (timeline.revision() != revision) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (!StudioTimeline.validClips(timeline.clips(), cuts.size())) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		return timeline;
	}

	@GetMapping("/exports/{export}")
	ResponseEntity<Resource> download(@PathVariable UUID id, @PathVariable String export, @AuthenticationPrincipal OidcUser user) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (!export.matches("[0-9a-f]{64}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var file = files.editorExport(id, export);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("video/mp4"))
				.header(HttpHeaders.CONTENT_DISPOSITION, StudioDownloads.edited(id, job.script(), export, false))
				.body(new FileSystemResource(file));
	}

	@GetMapping("/exports/{export}/captions")
	ResponseEntity<Resource> downloadCaptions(@PathVariable UUID id, @PathVariable String export, @AuthenticationPrincipal OidcUser user) {
		var job = load(id, users.idForSubject(user.getSubject()));
		if (!export.matches("[0-9a-f]{64}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var file = files.editorCaptionFile(id, export);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("text/vtt;charset=UTF-8"))
				.header(HttpHeaders.CONTENT_DISPOSITION, StudioDownloads.edited(id, job.script(), export, true))
				.body(new FileSystemResource(file));
	}

	private Studio.Job load(UUID flow, long owner) {
		return jobs.find(flow, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}
}
