package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.servlet.http.HttpServletRequest;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/flows/{id}/studio/timeline/media")
class StudioVisualController {
	private final StudioRepository jobs;
	private final StudioVisualRepository visuals;
	private final Users users;
	private final StudioFiles files;
	private final StudioTranscodeSlots slots;

	StudioVisualController(StudioRepository jobs, StudioVisualRepository visuals, Users users, StudioFiles files,
			StudioTranscodeSlots slots) {
		this.jobs = jobs;
		this.visuals = visuals;
		this.users = users;
		this.files = files;
		this.slots = slots;
	}

	@GetMapping
	List<StudioVisual.Asset> assets(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user) {
		owner(id, user);
		return visuals.assets(id);
	}

	@PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
	ResponseEntity<StudioVisual.Asset> upload(@PathVariable UUID id, @RequestParam String name,
			@AuthenticationPrincipal OidcUser user, HttpServletRequest request) {
		long owner = owner(id, user);
		var label = name.replaceAll("[\\p{Cntrl}]", "").strip();
		if (label.isBlank() || label.length() > 140) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var lower = label.toLowerCase(Locale.ROOT);
		StudioVisual.Kind kind;
		if (lower.endsWith(".mp4")) kind = StudioVisual.Kind.VIDEO;
		else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")) kind = StudioVisual.Kind.PHOTO;
		else throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);

		long limit = kind == StudioVisual.Kind.PHOTO ? StudioFiles.MAX_PHOTO_BYTES : StudioVisual.MAX_VIDEO_BYTES;
		if (request.getContentLengthLong() > limit) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		if (visuals.assets(id).size() >= StudioVisual.MAX_ASSETS) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try (var input = request.getInputStream()) {
			var asset = files.saveEditorVisual(id, label, kind, input);
			boolean stored = false;
			try {
				stored = visuals.add(id, owner, asset);
				if (!stored) throw new ResponseStatusException(HttpStatus.CONFLICT);
				return ResponseEntity.status(HttpStatus.CREATED).body(asset);
			} finally {
				if (!stored) {
					Files.deleteIfExists(files.editorVisualThumbnail(id, asset));
					Files.deleteIfExists(files.editorVisual(id, asset));
				}
			}
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			slots.release();
		}
	}

	@GetMapping("/{media}/content")
	ResponseEntity<Resource> content(@PathVariable UUID id, @PathVariable UUID media, @AuthenticationPrincipal OidcUser user) {
		owner(id, user);
		var asset = visuals.assets(id).stream().filter(item -> item.id().equals(media)).findFirst()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var file = files.editorVisual(id, asset);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var type = asset.kind() == StudioVisual.Kind.PHOTO ? MediaType.IMAGE_PNG : MediaType.parseMediaType("video/mp4");
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).body(new FileSystemResource(file));
	}

	@GetMapping("/{media}/thumbnail")
	ResponseEntity<Resource> thumbnail(@PathVariable UUID id, @PathVariable UUID media, @AuthenticationPrincipal OidcUser user) {
		owner(id, user);
		var asset = visuals.assets(id).stream().filter(item -> item.id().equals(media)).findFirst()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var file = files.editorVisualThumbnail(id, asset);
		if (!Files.isRegularFile(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var contentType = asset.kind() == StudioVisual.Kind.PHOTO ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG;
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(contentType)
				.body(new FileSystemResource(file));
	}

	private long owner(UUID flow, OidcUser user) {
		var owner = users.idForSubject(user.getSubject());
		if (jobs.find(flow, owner).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return owner;
	}
}
