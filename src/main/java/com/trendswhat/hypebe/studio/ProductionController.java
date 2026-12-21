package com.trendswhat.hypebe.studio;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/flows/{id}/studio/production")
class ProductionController {
	private final Users users;
	private final ProductionRepository repository;
	private final ProductionMedia media;
	private final StudioFiles files;

	ProductionController(Users users, ProductionRepository repository, ProductionMedia media, StudioFiles files) {
		this.users = users;
		this.repository = repository;
		this.media = media;
		this.files = files;
	}

	record Snapshot(String csrf, Production.View state) {}

	@GetMapping
	ResponseEntity<Snapshot> get(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		var state = repository.find(id, users.idForSubject(user.getName())).map(Production::view).orElse(null);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Snapshot(csrf.getToken(), state));
	}

	@PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
	Production.View command(@PathVariable UUID id, Principal user, @RequestBody Production.Command command) {
		if (command.action() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		return repository.command(id, users.idForSubject(user.getName()), command).view();
	}

	@GetMapping("/{asset}")
	ResponseEntity<FileSystemResource> asset(@PathVariable UUID id, @PathVariable String asset, Principal user) {
		var p = repository.find(id, users.idForSubject(user.getName())).orElseThrow(ProductionController::missing);
		int i = asset.endsWith("1") ? 1 : 0;
		Path path;
		String type = "video/mp4";
		switch (asset) {
			case "reference-0", "reference-1" -> {
				if (p.photos[i] == null) throw missing();
				path = files.photo(id, i, p.photos[i]);
				type = "image/jpeg";
			}
			case "cut-0", "cut-1" -> {
				if (p.plan == null || !p.view().cuts().get(i).ready()) throw missing();
				path = media.clip(id, i);
			}
			case "score" -> {
				if (p.score == null) throw missing();
				path = files.editorAudio(id, p.score.id());
				type = "audio/wav";
			}
			case "final" -> {
				if (p.phase != Production.Phase.COMPLETE) throw missing();
				path = p.score == null ? files.video(id) : media.preview(id);
			}
			default -> throw missing();
		}
		if (!Files.isRegularFile(path)) throw missing();
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(type))
				.body(new FileSystemResource(path));
	}

	private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
}
