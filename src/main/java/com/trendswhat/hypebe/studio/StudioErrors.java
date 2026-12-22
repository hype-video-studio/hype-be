package com.trendswhat.hypebe.studio;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {StudioScriptController.class, StudioPhotoController.class, StudioVideoController.class,
		StudioTimelineController.class, StudioAudioController.class})
class StudioErrors {
	@ExceptionHandler(EditorWorker.NoFaces.class)
	ResponseEntity<Map<String, String>> noFaces() {
		return ResponseEntity.unprocessableContent().body(Map.of("reason", "NO_FACES"));
	}

	@ExceptionHandler(ProviderMedia.Unsupported.class)
	ResponseEntity<Map<String, String>> unsupportedProviderInput() {
		return ResponseEntity.unprocessableContent().body(Map.of("code", "TRAVEL_MEDIA_REQUIRED"));
	}
}
