package com.trendswhat.hypebe.production.controller;

import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.dto.ProductionDtos.Snapshot;
import com.trendswhat.hypebe.production.dto.ProductionDtos.View;
import com.trendswhat.hypebe.production.service.ProductionService;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/{id}/studio/production")
class ProductionController {
	private final AuthService auth;
	private final ProductionService production;

	ProductionController(AuthService auth, ProductionService production) {
		this.auth = auth;
		this.production = production;
	}

	@GetMapping
	ResponseEntity<Snapshot> get(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new Snapshot(csrf.getToken(), production.get(id, auth.userId(user))));
	}

	@PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
	View command(@PathVariable UUID id, Principal user, @RequestBody Production.Command command) {
		return production.command(id, auth.userId(user), command);
	}

	@GetMapping("/{asset}")
	ResponseEntity<Resource> asset(@PathVariable UUID id, @PathVariable String asset, Principal user) {
		var file = production.asset(id, asset, auth.userId(user));
		return StudioResources.file(file.path(), MediaType.parseMediaType(file.contentType()));
	}
}
