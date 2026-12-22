package com.trendswhat.hypebe.editor.controller;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.EditorDtos.Preview;
import com.trendswhat.hypebe.editor.dto.EditorDtos.TimelineView;
import com.trendswhat.hypebe.editor.service.StudioTimelineService;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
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
@RequestMapping("/api/flows/{id}/studio/timeline")
class StudioTimelineController {
	private final AuthService auth;
	private final StudioTimelineService timeline;

	StudioTimelineController(AuthService auth, StudioTimelineService timeline) {
		this.auth = auth;
		this.timeline = timeline;
	}

	@GetMapping
	TimelineView view(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			Principal user) {
		return timeline.view(id, version, auth.userId(user));
	}

	@PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioTimeline.Arrangement save(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			Principal user, @Valid @RequestBody StudioTimeline.Arrangement edit) {
		return timeline.save(id, version, auth.userId(user), edit);
	}

	@PostMapping(value = "/previews", consumes = MediaType.APPLICATION_JSON_VALUE)
	Preview preview(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			Principal user, @Valid @RequestBody StudioTimeline.Arrangement edit) {
		return timeline.preview(id, version, auth.userId(user), edit);
	}

	@GetMapping("/previews/{preview}")
	ResponseEntity<Resource> previewFile(@PathVariable UUID id, @PathVariable String preview,
			Principal user) {
		return StudioResources.file(timeline.previewFile(id, preview, auth.userId(user)), StudioResources.MP4);
	}

	@GetMapping("/scene-changes")
	List<Integer> sceneChanges(@PathVariable UUID id, @RequestParam(required = false) UUID version,
			Principal user) {
		return timeline.sceneChanges(id, version, auth.userId(user));
	}

	@GetMapping("/references/{cut}")
	ResponseEntity<Resource> photo(@PathVariable UUID id, @PathVariable int cut, @RequestParam(required = false) UUID version,
			Principal user) {
		return StudioResources.file(timeline.photo(id, cut, version, auth.userId(user)), MediaType.IMAGE_JPEG);
	}

	@GetMapping("/filmstrip")
	ResponseEntity<Resource> filmstrip(@PathVariable UUID id, @RequestParam(required = false) UUID version, Principal user) {
		return StudioResources.file(timeline.frame(id, null, version, auth.userId(user)), MediaType.IMAGE_JPEG);
	}

	@GetMapping("/frames/{frame}")
	ResponseEntity<Resource> frame(@PathVariable UUID id, @PathVariable int frame, @RequestParam(required = false) UUID version,
			Principal user) {
		return StudioResources.file(timeline.frame(id, frame, version, auth.userId(user)), MediaType.IMAGE_JPEG);
	}
}
