package com.trendswhat.hypebe.studio.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.ScriptDtos;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.service.StudioScriptService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio")
public class StudioScriptController {
	private final AuthService auth;
	private final StudioScriptService scripts;

	public StudioScriptController(AuthService auth, StudioScriptService scripts) {
		this.auth = auth;
		this.scripts = scripts;
	}

	@PostMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<StudioDtos.View> script(@PathVariable UUID id, Principal user,
			@Valid @RequestBody Studio.Selection selection, @RequestParam(required = false) String writer) {
		return ResponseEntity.accepted().body(scripts.script(id, auth.userId(user), selection, writer));
	}

	@PutMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioDtos.View editScript(@PathVariable UUID id, Principal user, @Valid @RequestBody ScriptDtos.ScriptEdit edit) {
		return scripts.editScript(id, auth.userId(user), edit);
	}

	@PutMapping(value = "/script/order", consumes = MediaType.APPLICATION_JSON_VALUE)
	StudioDtos.View reorderScript(@PathVariable UUID id, Principal user, @Valid @RequestBody ScriptDtos.ScriptOrder edit) {
		return scripts.reorderScript(id, auth.userId(user), edit);
	}
}
