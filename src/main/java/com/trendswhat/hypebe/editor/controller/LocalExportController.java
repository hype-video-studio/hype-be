package com.trendswhat.hypebe.editor.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos.Page;
import com.trendswhat.hypebe.editor.service.LocalExportHistory;
import com.trendswhat.hypebe.editor.service.StudioExportBundle;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
@RequestMapping("/api/flows/{id}/studio/audio-edit/versions")
class LocalExportController {
	private final AuthService auth;
	private final LocalExportHistory history;
	private final StudioFiles files;

	LocalExportController(AuthService auth, LocalExportHistory history, StudioFiles files) {
		this.auth = auth;
		this.history = history;
		this.files = files;
	}

	@GetMapping
	Page versions(@PathVariable UUID id, Principal user,
			@RequestParam(defaultValue = "1") int page) {
		return history.list(id, auth.userId(user), page);
	}

	@GetMapping("/{revision}/bundle")
	void bundle(@PathVariable UUID id, Principal user, @PathVariable String revision,
			HttpServletResponse response) throws IOException {
		var saved = history.load(id, auth.userId(user), revision);
		var file = files.editorExport(id, saved.video());
		var vtt = saved.captions() ? files.editorCaptionFile(id, saved.video()) : null;
		if (!Files.isRegularFile(file) || vtt != null && !Files.isRegularFile(vtt))
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		response.setContentType("application/zip");
		response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
		response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
				.filename("Hype-" + revision.substring(0, 8) + ".zip").build().toString());
		StudioExportBundle.write(response.getOutputStream(), revision, file, vtt, saved.credits());
	}
}
