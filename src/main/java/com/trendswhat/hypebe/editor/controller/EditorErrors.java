package com.trendswhat.hypebe.editor.controller;

import java.util.Map;

import com.trendswhat.hypebe.editor.service.EditorWorker;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {StudioExportController.class, StudioTimelineController.class})
class EditorErrors {
	@ExceptionHandler(EditorWorker.NoFaces.class)
	ResponseEntity<Map<String, String>> noFaces() {
		return ResponseEntity.unprocessableContent().body(Map.of("reason", "NO_FACES"));
	}
}
