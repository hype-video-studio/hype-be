package com.trendswhat.hypebe.project.controller;

import java.io.IOException;
import java.security.Principal;
import java.util.List;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.project.dto.LocalProjectDtos.Created;
import com.trendswhat.hypebe.project.service.LocalImportService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalProjectController {
	private final AuthService auth;
	private final LocalImportService imports;

	LocalProjectController(AuthService auth, LocalImportService imports) {
		this.auth = auth;
		this.imports = imports;
	}

	@PostMapping(value = "/api/flows/local-project", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, headers = "X-Hype-Import=1")
	ResponseEntity<Created> create(@RequestParam @NotBlank @Size(max = 100) String title, @RequestParam boolean sample,
			@RequestParam(defaultValue = "false") boolean keepSound,
			@RequestParam(defaultValue = "false") boolean fileCaptions,
			@RequestParam(required = false, name = "files") List<MultipartFile> uploads, Principal user)
			throws IOException {
		var id = imports.create(auth.userId(user), title, sample, keepSound, fileCaptions, uploads);
		return ResponseEntity.status(HttpStatus.CREATED).body(new Created(id));
	}

	@ExceptionHandler(LocalImportService.ImportFailure.class)
	ResponseEntity<ProblemDetail> failed(LocalImportService.ImportFailure error) {
		var problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, error.getMessage());
		return ResponseEntity.unprocessableContent().body(problem);
	}
}
