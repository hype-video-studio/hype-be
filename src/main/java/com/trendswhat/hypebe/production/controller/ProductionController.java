package com.trendswhat.hypebe.production.controller;

import java.io.IOException;
import java.security.Principal;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.web.StudioResources;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.domain.ProductionChanged;
import com.trendswhat.hypebe.production.dto.ProductionDtos.Snapshot;
import com.trendswhat.hypebe.production.dto.ProductionDtos.View;
import com.trendswhat.hypebe.production.service.ProductionService;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/flows/{id}/studio/production")
class ProductionController {
	private final ConcurrentHashMap<UUID, Set<SseEmitter>> listeners = new ConcurrentHashMap<>();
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

	@GetMapping(value="/events", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> events(@PathVariable UUID id, Principal user) throws IOException {
		if (production.get(id, auth.userId(user)) == null) return ResponseEntity.notFound().build();
		var stream = new SseEmitter(180_000L);
		Runnable remove = () -> listeners.computeIfPresent(id, (key, group) -> {
			group.remove(stream);
			return group.isEmpty() ? null : group;
		});
		stream.onCompletion(remove);
		stream.onTimeout(remove);
		stream.onError(error -> remove.run());
		listeners.compute(id, (key, group) -> {
			if (group == null) group = ConcurrentHashMap.newKeySet();
			group.add(stream);
			return group;
		});
		stream.send(SseEmitter.event().data("ready"));
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no").body(stream);
	}

	@TransactionalEventListener
	void changed(ProductionChanged event) {
		var group = listeners.get(event.id());
		if (group == null) return;
		for (var stream : group) Thread.startVirtualThread(() -> {
			try {
				stream.send(SseEmitter.event().data("changed"));
			} catch (IOException | IllegalStateException disconnected) {
				stream.complete();
			}
		});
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
