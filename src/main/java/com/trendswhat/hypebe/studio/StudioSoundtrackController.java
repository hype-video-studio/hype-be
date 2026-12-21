package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.security.Principal;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import com.trendswhat.hypebe.auth.repository.Users;

import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.Studio.Status.*;

@RestController
@RequestMapping("/api/flows/{id}/studio")
class StudioSoundtrackController {
	private final StudioRepository jobs;
	private final Users users;
	private final StudioFiles files;
	private final StudioQueries queries;

	StudioSoundtrackController(StudioRepository jobs, Users users, StudioFiles files,
			StudioQueries queries) {
		this.jobs = jobs;
		this.users = users;
		this.files = files;
		this.queries = queries;
	}

	@PutMapping(value = "/audio", consumes = {"audio/mpeg", MediaType.APPLICATION_OCTET_STREAM_VALUE})
	Studio.View uploadAudio(@PathVariable UUID id, Principal user, HttpServletRequest request) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		requireAudioReview(job);
		if (request.getContentLengthLong() > 20_000_000) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		String upload;
		try (var input = request.getInputStream()) {
			upload = files.saveAudio(id, input);
		} catch (IOException ex) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
		if (!replaceAudio(job, owner, upload, false)) {
			files.removeAudio(id, upload);
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		files.removeAudio(id, job.audioUpload());
		return queries.view(id, owner);
	}

	@DeleteMapping("/audio")
	Studio.View removeAudio(@PathVariable UUID id, Principal user) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		requireAudioReview(job);
		if (job.audioUpload() != null) {
			if (!replaceAudio(job, owner, null, false)) throw new ResponseStatusException(HttpStatus.CONFLICT);
			files.removeAudio(id, job.audioUpload());
		}
		return queries.view(id, owner);
	}

	@GetMapping("/audio")
	ResponseEntity<Resource> uploadedAudio(@PathVariable UUID id, Principal user) {
		var job = queries.load(id, users.idForSubject(user.getName()));
		if (job.audioUpload() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		return StudioResources.file(files.audio(id, job.audioUpload()), MediaType.parseMediaType("audio/mpeg"));
	}

	@PostMapping(value = "/audio/silent", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View muteAudio(@PathVariable UUID id, Principal user) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		requireAudioReview(job);
		if (!replaceAudio(job, owner, null, true)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		files.removeAudio(id, job.audioUpload());
		return queries.view(id, owner);
	}

	private boolean replaceAudio(Studio.Job job, long owner, String upload, boolean mute) {
		var selection = job.selection();
		if (mute) selection = selection.withoutScore();
		var assets = job.assets().stream()
				.filter(asset -> asset.segment() != null || (!mute && upload == null)).toList();
		var status = job.status() == VIDEO_UNCERTAIN ? VIDEO_FAILED : job.status();
		return jobs.updateRenderState(job, owner, status, selection, upload, assets);
	}

	private static void requireAudioReview(Studio.Job job) {
		if (!job.audioRecoverable()) throw new ResponseStatusException(HttpStatus.CONFLICT);
	}
}
