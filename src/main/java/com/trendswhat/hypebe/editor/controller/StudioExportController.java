package com.trendswhat.hypebe.editor.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioDownloads;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos;
import com.trendswhat.hypebe.editor.service.StudioExportService;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/flows/{id}/studio/audio-edit/exports")
class StudioExportController {
	private final AuthService auth;
	private final StudioQueries queries;
	private final StudioFiles files;
	private final StudioExportService exports;

	StudioExportController(AuthService auth, StudioQueries queries, StudioFiles files, StudioExportService exports) {
		this.auth = auth;
		this.queries = queries;
		this.files = files;
		this.exports = exports;
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioExportDtos.Export export(@PathVariable UUID id, Principal user,
			@Valid @RequestBody StudioExportDtos.ExportRequest request) {
		return exports.export(id, auth.userId(user), request);
	}

	@GetMapping("/{export}")
	ResponseEntity<Resource> download(@PathVariable UUID id, @PathVariable String export, Principal user) {
		return download(id, export, user, false);
	}

	@GetMapping("/{export}/captions")
	ResponseEntity<Resource> downloadCaptions(@PathVariable UUID id, @PathVariable String export, Principal user) {
		return download(id, export, user, true);
	}

	private ResponseEntity<Resource> download(UUID id, String export, Principal user, boolean captions) {
		var job = queries.load(id, auth.userId(user));
		if (!export.matches("[0-9a-f]{64}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		var file = captions ? files.editorCaptionFile(id, export) : files.editorExport(id, export);
		return StudioResources.file(file, captions ? StudioResources.VTT : StudioResources.MP4,
				StudioDownloads.edited(id, job.script(), export, captions));
	}
}
