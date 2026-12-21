package com.trendswhat.hypebe.studio;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {StudioScriptController.class, StudioPhotoController.class, StudioVideoController.class})
class StudioErrors {
	@ExceptionHandler(ProviderMedia.Unsupported.class)
	ResponseEntity<Map<String, String>> unsupportedProviderInput() {
		return ResponseEntity.unprocessableContent().body(Map.of("code", "TRAVEL_MEDIA_REQUIRED"));
	}
}
