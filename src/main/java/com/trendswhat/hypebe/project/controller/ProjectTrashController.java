package com.trendswhat.hypebe.project.controller;

import java.security.Principal;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.project.domain.TrashSnapshot;
import com.trendswhat.hypebe.project.dto.ProjectTrashDtos.Approval;
import com.trendswhat.hypebe.project.dto.ProjectTrashDtos.Result;
import com.trendswhat.hypebe.project.dto.ProjectTrashDtos.Selection;
import com.trendswhat.hypebe.project.service.ProjectService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/trash")
class ProjectTrashController {
	private final AuthService auth;
	private final ProjectService projects;

	ProjectTrashController(AuthService auth, ProjectService projects) {
		this.auth = auth;
		this.projects = projects;
	}

	@PostMapping(value = "/move", consumes = MediaType.APPLICATION_JSON_VALUE)
	Result move(@Valid @RequestBody Selection selection, Principal user) {
		return projects.moveToTrash(auth.userId(user), selection.ids());
	}

	@GetMapping("/preview")
	ResponseEntity<TrashSnapshot> preview(Principal user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(projects.previewTrash(auth.userId(user)));
	}

	@PostMapping(value = "/empty", consumes = MediaType.APPLICATION_JSON_VALUE)
	Result empty(@Valid @RequestBody Approval approval, Principal user) {
		return projects.emptyTrash(auth.userId(user), approval.revision());
	}
}
