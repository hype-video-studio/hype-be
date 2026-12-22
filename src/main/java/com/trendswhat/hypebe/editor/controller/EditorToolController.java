package com.trendswhat.hypebe.editor.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.service.EditorAccess;
import com.trendswhat.hypebe.editor.service.EditorWorker;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/flows/{id}/studio/edit-tools")
class EditorToolController {
	private final EditorAccess access;
	private final AuthService users;
	private final StudioTranscodeSlots slots;
	private final ObjectMapper json;

	EditorToolController(EditorAccess access, AuthService users, StudioTranscodeSlots slots, ObjectMapper json) {
		this.access = access;
		this.users = users;
		this.slots = slots;
		this.json = json;
	}

	record Line(@Min(0) @Max(StudioTimeline.MAX_EDIT_FRAMES - 1) int start,
			@Min(1) @Max(StudioTimeline.MAX_EDIT_FRAMES) int end, @NotBlank @Size(max = 300) String text) {}

	record Request(@NotNull @Size(min = 1, max = 80) List<@NotNull @Valid Line> lines,
			@Pattern(regexp = "en|ko|ja|zh") String source, @Pattern(regexp = "en|ko|ja|zh") String target,
			@Pattern(regexp = "[FM][1-5]") String voice) {
		public boolean valid(boolean voiceTask) {
			if (!voiceTask && target == null) return false;
			int previous = 0;
			int characters = 0;
			for (var line : lines) {
				if (line.start() < previous || line.end() <= line.start()) return false;
				previous = line.end();
				characters += line.text().length();
			}
			return characters <= (voiceTask ? 1600 : 8000);
		}
	}

	private void check(UUID id, Principal user) {
		access.requireJob(id, users.userId(user));
		if (!EditorWorker.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
	}

	@GetMapping
	ResponseEntity<Map<String,String>> options(@PathVariable UUID id, Principal user, CsrfToken csrf) {
		check(id, user);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("csrf", csrf.getToken()));
	}

	// Generated audio is an ephemeral preview. The regular media endpoint only
	// receives it once the editor has approved adding it to this project.
	@PostMapping(value = "/{task:translate|narrate}", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<?> generate(@PathVariable UUID id, @PathVariable String task, Principal user,
			@Valid @RequestBody Request request) throws IOException {
		check(id, user);
		boolean voice = task.equals("narrate");
		if (!request.valid(voice)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		try (var permit = slots.acquire()) {
			var work = Files.createTempDirectory("hype-edit-");
			try {
				var payload = json.createObjectNode();
				if (voice) {
					payload.set("lines", json.valueToTree(request.lines()));
					payload.put("voice", request.voice() == null ? "F1" : request.voice());
				} else {
					payload.set("lines", json.valueToTree(request.lines().stream().map(Line::text).toList()));
					payload.put("target", request.target());
					if (request.source() != null) payload.put("source", request.source());
				}
				EditorWorker.run(work, task, json.writeValueAsString(payload), null);
				if (voice) {
					var sound = work.resolve("narration.wav");
					if (Files.size(sound) > StudioAudio.MAX_UPLOAD_BYTES) throw new IOException("Voice exceeds upload limit");
					return ResponseEntity.ok().cacheControl(CacheControl.noStore())
							.contentType(MediaType.parseMediaType("audio/wav")).body(Files.readAllBytes(sound));
				}
				var lines = json.readValue(work.resolve("translated.json").toFile(), String[].class);
				if (lines.length != request.lines().size()) throw new IOException("Incomplete translation");
				return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("lines", lines));
			} catch (IOException invalid) {
				String reason = Files.exists(work.resolve("too-long")) ? "VOICE_TOO_LONG"
						: Files.exists(work.resolve("language")) ? "VOICE_LANGUAGE" : "PROCESS_FAILED";
				return ResponseEntity.unprocessableContent().body(Map.of("reason", reason));
			} finally {
				MediaProcess.clear(work);
			}
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
	}
}
