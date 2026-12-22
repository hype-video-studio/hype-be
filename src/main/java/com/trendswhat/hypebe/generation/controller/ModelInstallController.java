package com.trendswhat.hypebe.generation.controller;

import com.trendswhat.hypebe.generation.domain.ModelInstallation.Selection;
import com.trendswhat.hypebe.generation.dto.ModelInstallDtos.Menu;
import com.trendswhat.hypebe.generation.dto.ModelInstallDtos.Status;
import com.trendswhat.hypebe.generation.dto.ModelInstallDtos.Stop;
import com.trendswhat.hypebe.generation.service.LocalModelInstaller;
import com.trendswhat.hypebe.generation.service.LocalModelInstaller.Conflict;
import com.trendswhat.hypebe.generation.service.LocalModelInstaller.Unavailable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/studio/device/models")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
@ConditionalOnProperty("studio.model-store.directory")
public class ModelInstallController {
	private final LocalModelInstaller installer;

	public ModelInstallController(LocalModelInstaller installer) {
		this.installer = installer;
	}

	// Spring's normal session and CSRF checks also apply. This feature only belongs to the local gateway.
	@ModelAttribute
	public void local(HttpServletRequest request, HttpServletResponse response) {
		response.setHeader("Cache-Control", "private, no-store");
		String host = request.getHeader("Host");
		String site = request.getHeader("Sec-Fetch-Site");
		if (!"127.0.0.1".equals(request.getRemoteAddr()) || !"1".equals(request.getHeader("X-Hype-Offline"))
				|| host == null || !host.matches("127\\.0\\.0\\.1:[0-9]{1,5}")
				|| (site != null && !"same-origin".equals(site))
				|| ("POST".equals(request.getMethod()) && !("http://" + host).equals(request.getHeader("Origin")))) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN);
		}
	}

	@GetMapping
	Menu inspect(CsrfToken csrf) {
		return new Menu(installer.catalog(), installer.latest(), csrf.getToken());
	}

	@GetMapping("/status")
	Status status() {
		return new Status(installer.latest());
	}

	@PostMapping(value = "/install", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status start(@Valid @RequestBody Selection selection) {
		return new Status(installer.start(selection));
	}

	@PostMapping(value = "/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
	Status cancel(@Valid @RequestBody Stop stop) {
		return new Status(installer.cancel(stop.task()));
	}

	@ExceptionHandler(Conflict.class)
	@ResponseStatus(HttpStatus.CONFLICT)
	void conflict() {}

	@ExceptionHandler(Unavailable.class)
	@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
	void unavailable() {}
}
