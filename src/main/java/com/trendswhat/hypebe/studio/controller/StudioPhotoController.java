package com.trendswhat.hypebe.studio.controller;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.dto.StudioPhotoDtos.PhotoChoiceRequest;
import com.trendswhat.hypebe.studio.dto.StudioPhotoDtos.PhotoMenu;
import com.trendswhat.hypebe.studio.dto.StudioPhotoDtos.PhotoRetryRequest;
import com.trendswhat.hypebe.studio.service.StudioPhotoService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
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
class StudioPhotoController {
	private final AuthService auth;
	private final StudioPhotoService photos;

	StudioPhotoController(AuthService auth, StudioPhotoService photos) {
		this.auth = auth;
		this.photos = photos;
	}

	@GetMapping("/photos/{index}")
	ResponseEntity<Resource> photo(@PathVariable UUID id, @PathVariable int index, Principal user) {
		return StudioResources.file(photos.photo(id, index, auth.userId(user)), MediaType.IMAGE_JPEG);
	}

	@GetMapping(value = "/photos/{index}/choices", params = "quick=true")
	ResponseEntity<PhotoMenu> savedPhotoChoices(@PathVariable UUID id, @PathVariable int index,
			Principal user, CsrfToken csrf) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(photos.savedPhotoChoices(id, index, auth.userId(user), csrf.getToken()));
	}

	@GetMapping("/photos/{index}/choices")
	List<PhotoChoice> photoChoices(@PathVariable UUID id, @PathVariable int index,
			Principal user) {
		return photos.photoChoices(id, index, auth.userId(user));
	}

	@PostMapping(value = "/photos/{index}/generate", consumes = MediaType.APPLICATION_JSON_VALUE)
	PhotoChoice generatePhoto(@PathVariable UUID id, @PathVariable int index,
			Principal user, @Valid @RequestBody PhotoChoiceRequest request) {
		return photos.generatePhoto(id, index, auth.userId(user), request);
	}

	@GetMapping("/photos/{index}/choices/{choiceId}")
	ResponseEntity<Resource> photoChoicePreview(@PathVariable UUID id, @PathVariable int index,
			@PathVariable String choiceId, Principal user) {
		return StudioResources.file(photos.photoChoicePreview(id, index, choiceId, auth.userId(user)),
				MediaType.IMAGE_JPEG);
	}

	@PutMapping(value = "/photos/{index}/choices/{choiceId}", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioDtos.View choosePhoto(@PathVariable UUID id, @PathVariable int index, @PathVariable String choiceId,
			Principal user, @Valid @RequestBody PhotoChoiceRequest request) {
		return photos.choosePhoto(id, index, choiceId, auth.userId(user), request);
	}

	@PutMapping(value = "/photos/{index}/upload", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE,
			MediaType.APPLICATION_OCTET_STREAM_VALUE})
	StudioDtos.View uploadPhoto(@PathVariable UUID id, @PathVariable int index, @RequestParam String revision,
			Principal user, HttpServletRequest request) {
		return photos.uploadPhoto(id, index, revision, auth.userId(user),
				request.getContentLengthLong(), request::getInputStream);
	}

	@PostMapping(value = "/photos/retry", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<StudioDtos.View> retryPhotos(@PathVariable UUID id, Principal user,
			@Valid @RequestBody PhotoRetryRequest request) {
		var result = photos.retryPhotos(id, auth.userId(user), request);
		return ResponseEntity.status(result.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result.view());
	}

	@ExceptionHandler(StudioPhotoService.DuplicateReference.class)
	ResponseEntity<Map<String, Integer>> duplicateReference(StudioPhotoService.DuplicateReference error) {
		return ResponseEntity.unprocessableContent().body(Map.of("duplicateCut", error.number));
	}
}
