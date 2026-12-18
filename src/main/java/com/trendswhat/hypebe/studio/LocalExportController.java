package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
@RequestMapping("/api/flows/{id}/studio/audio-edit/versions")
class LocalExportController {
	private final Users users;
	private final LocalExportHistory history;
	private final StudioFiles files;

	LocalExportController(Users users, LocalExportHistory history, StudioFiles files) {
		this.users = users;
		this.history = history;
		this.files = files;
	}

	@GetMapping
	LocalExportHistory.Page versions(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user,
			@RequestParam(defaultValue = "1") int page) {
		return history.list(id, users.idForSubject(user.getSubject()), page);
	}

	@GetMapping("/{revision}/bundle")
	void bundle(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @PathVariable String revision,
			HttpServletResponse response) throws IOException {
		var saved = history.load(id, users.idForSubject(user.getSubject()), revision);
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
