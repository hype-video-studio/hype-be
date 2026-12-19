package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Entirely local. The browser sends a bounded inverse-depth grid, never an executable model, URL or file path. */
@RestController
@RequestMapping("/api/flows/{id}/studio/motion")
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class DepthVideoController {
	private final Users users;
	private final LocalRenditions copies;
	private final StudioTranscodeSlots slots;
	private final StudioFiles files;
	private final LocalMovie movie;

	DepthVideoController(Users users, LocalRenditions copies, StudioTranscodeSlots slots, StudioFiles files, LocalMovie movie) {
		this.users = users;
		this.copies = copies;
		this.slots = slots;
		this.files = files;
		this.movie = movie;
	}

	record Plan(String revision, List<Scene> cuts, String csrf) {}
	record Scene(int index, String title, int seconds, boolean upload, boolean available) {}
	record Result(UUID id) {}
	record Grid(int index, byte[] map) {}
	record Request(String revision, DepthCamera.Path path, int strength, List<Grid> grids) {
		void verify(Studio.Job job, boolean preview) {
			if (!job.generationRevision().equals(revision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
			var cuts = job.script().cuts();
			if (path == null || strength < 1 || strength > 3 || grids == null || grids.isEmpty()
					|| grids.size() > (preview ? 1 : cuts.size())) throw invalid();
			int last = -1;
			for (var grid : grids) {
				if (grid == null || grid.index() <= last || grid.index() >= cuts.size() || grid.map() == null
						|| grid.map().length != DepthCamera.W * DepthCamera.H) throw invalid();
				last = grid.index();
			}
		}
		private ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
	}

	@GetMapping
	Plan info(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, CsrfToken csrf) {
		var job = copies.eligible(id, users.idForSubject(user.getSubject()));
		var scenes = new ArrayList<Scene>();
		for (var cut : job.script().cuts()) {
			scenes.add(new Scene(scenes.size(), cut.title(), cut.endSecond() - cut.startSecond(),
					cut.photo().origin() == Studio.PhotoOrigin.UPLOAD, PortraitCamera.available(cut.photo())));
		}
		return new Plan(job.generationRevision(), scenes, csrf.getToken());
	}

	private DepthCamera camera(UUID id, Studio.Job job, Request request, Grid grid) throws IOException {
		var photo = job.script().cuts().get(grid.index()).photo();
		var source = files.photo(id, grid.index(), photo);
		return new DepthCamera(StudioFiles.portrait(source), grid.map(), request.path(), request.strength(), grid.index());
	}

	@PostMapping(value = "/preview", consumes = MediaType.APPLICATION_JSON_VALUE, produces = "video/mp4")
	byte[] preview(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @RequestBody Request body)
			throws IOException, InterruptedException {
		var job = copies.eligible(id, users.idForSubject(user.getSubject()));
		body.verify(job, true);
		if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			var work = Files.createTempDirectory(files.video(id).getParent(), "motion-");
			try {
				DepthRenderer.single(work, camera(id, job, body, body.grids().getFirst()), 4, true, "check.mp4");
				return Files.readAllBytes(work.resolve("check.mp4"));
			} finally { StudioFiles.clear(work); }
		} finally { slots.release(); }
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
	Result create(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @RequestBody Request body) {
		long owner = users.idForSubject(user.getSubject());
		body.verify(copies.eligible(id, owner), false);
		return render(id, owner, body.revision(), (target, job, file) -> {
			var work = Files.createTempDirectory(file.getParent(), "depth-");
			try {
				var audio = job.audioUpload() == null ? null : files.audio(target, job.audioUpload());
				var original = new LocalRenditions.Original(job);
				if (body.grids().size() == job.script().cuts().size()) {
					var ready = DepthRenderer.complete(work, job, audio, files.originalFootage(target), out -> {
						for (var grid : body.grids()) {
							var cut = job.script().cuts().get(grid.index());
							camera(target, job, body, grid).stream(out, (cut.endSecond() - cut.startSecond()) * 24, false);
						}
					});
					copies.publish(target, owner, original, "입체 영상", ready, file);
				} else {
					var shots = renderSome(body, job, target, work);
					movie.compose(target, shots, job.selection().audioMode() != Studio.AudioMode.SILENT, audio,
							(ready, video) -> copies.publish(target, owner, original, "입체 영상", ready, video));
				}
			} finally { clean(work); }
		});
	}

	@PostMapping(value = "/framing", consumes = MediaType.APPLICATION_JSON_VALUE)
	Result frame(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @RequestBody PortraitCamera.Request body) {
		long owner = users.idForSubject(user.getSubject());
		body.verify(copies.eligible(id, owner));
		return render(id, owner, body.revision(), (target, job, file) -> {
			var shots = new ArrayList<LocalMovie.Shot>();
			for (var cut : job.script().cuts()) {
				int i = shots.size();
				var crop = body.views().stream().filter(view -> view.index() == i).findFirst().orElse(null);
				var source = files.photo(target, i, cut.photo());
				shots.add(new LocalMovie.Shot(source, false, cut.endSecond() - cut.startSecond(),
						LocalStoryboards.credit(cut.photo()), null, crop));
			}
			var audio = job.audioUpload() == null ? null : files.audio(target, job.audioUpload());
			var original = new LocalRenditions.Original(job);
			movie.compose(target, shots, job.selection().audioMode() != Studio.AudioMode.SILENT, audio, EditorResolution.FHD,
					(ready, video) -> copies.publish(target, owner, original, "세로 구도", ready, video));
		});
	}

	@FunctionalInterface private interface Render {
		void compose(UUID target, Studio.Job job, Path file) throws IOException, InterruptedException;
	}

	private Result render(UUID id, long owner, String revision, Render action) {
		if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		var target = UUID.randomUUID();
		var file = files.video(target);
		boolean staged = false;
		try {
			var job = copies.stage(id, owner, target, revision);
			staged = true;
			action.compose(target, job, file);
			return new Result(target);
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Check source files", error);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			if (staged && !Files.isRegularFile(file)) clean(file.getParent());
			slots.release();
		}
	}

	private ArrayList<LocalMovie.Shot> renderSome(Request body, Studio.Job job, UUID target, Path work)
			throws IOException, InterruptedException {
		var shots = new ArrayList<LocalMovie.Shot>();
		for (var cut : job.script().cuts()) {
			int i = shots.size();
			int seconds = cut.endSecond() - cut.startSecond();
			var grid = body.grids().stream().filter(g -> g.index() == i).findFirst().orElse(null);
			var source = files.photo(target, i, cut.photo());
			if (grid != null) {
				String name = "clip-" + i + ".mp4";
				DepthRenderer.single(work, camera(target, job, body, grid), seconds, false, name);
				source = work.resolve(name);
			}
			shots.add(new LocalMovie.Shot(source, grid != null, seconds, LocalStoryboards.credit(cut.photo())));
		}
		return shots;
	}

	private static void clean(Path work) {
		try { StudioFiles.clear(work); } catch (IOException ignored) {}
	}
}
