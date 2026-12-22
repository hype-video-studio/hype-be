package com.trendswhat.hypebe.studio.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioDownloads;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos.RecoveryRequest;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos.RedoRequest;
import com.trendswhat.hypebe.studio.dto.StudioVideoDtos.VideoRequest;
import com.trendswhat.hypebe.studio.service.StudioVideoService;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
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

@RestController
@RequestMapping("/api/flows/{id}/studio")
class StudioVideoController {
	private final AuthService auth;
	private final StudioVideoService videos;

	StudioVideoController(AuthService auth, StudioVideoService videos) {
		this.auth = auth;
		this.videos = videos;
	}

	@GetMapping
	StudioDtos.View view(@PathVariable UUID id, Principal user) {
		return videos.view(id, auth.userId(user));
	}

	@PostMapping(value = "/video", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<StudioDtos.View> createVideo(@PathVariable UUID id, Principal user,
			@RequestBody VideoRequest request) {
		var result = videos.createVideo(id, auth.userId(user), request);
		return ResponseEntity.status(result.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result.view());
	}

	@PostMapping(value = "/video/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<StudioDtos.View> redo(@PathVariable UUID id, Principal user,
			@Valid @RequestBody RedoRequest request) {
		return ResponseEntity.accepted().body(videos.redo(id, auth.userId(user), request));
	}

	@PutMapping("/video/versions/{version}/publish")
	StudioDtos.View publishVersion(@PathVariable UUID id, @PathVariable UUID version, Principal user) {
		return videos.publishVersion(id, version, auth.userId(user));
	}

	@PostMapping(value = "/video/recover", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioDtos.View restoreMissingSubmission(@PathVariable UUID id, Principal user,
			@RequestBody RecoveryRequest request) {
		return videos.restoreMissingSubmission(id, auth.userId(user), request);
	}

	@GetMapping("/video")
	ResponseEntity<Resource> video(@PathVariable UUID id, Principal user,
			@RequestParam(defaultValue = "false") boolean download, @RequestParam(required = false) UUID version) {
		var video = videos.video(id, auth.userId(user), version);
		return StudioResources.file(video.path(), StudioResources.MP4,
				download ? StudioDownloads.original(id, video.version()) : null);
	}

	@GetMapping(value = "/captions", produces = "text/vtt;charset=UTF-8")
	ResponseEntity<String> captions(@PathVariable UUID id, Principal user,
			@RequestParam(required = false) UUID version) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(StudioResources.VTT)
				.body(videos.captions(id, auth.userId(user), version));
	}

	@GetMapping("/video/thumbnail")
	ResponseEntity<Resource> videoThumbnail(@PathVariable UUID id, Principal user) {
		return StudioResources.file(videos.videoThumbnail(id, auth.userId(user)), MediaType.IMAGE_JPEG);
	}

	@GetMapping("/video/clips/{index}/thumbnail")
	ResponseEntity<Resource> thumbnail(@PathVariable UUID id, @PathVariable int index, Principal user,
			@RequestParam(required = false) UUID version) {
		return StudioResources.file(videos.thumbnail(id, index, auth.userId(user), version), MediaType.IMAGE_JPEG);
	}
}
