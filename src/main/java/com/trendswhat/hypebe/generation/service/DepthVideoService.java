package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.generation.domain.DepthCamera;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.FramingRequest;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Grid;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Plan;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Request;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Result;
import com.trendswhat.hypebe.generation.dto.DepthVideoDtos.Scene;
import com.trendswhat.hypebe.studio.domain.PortraitCamera;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.LocalMovie;
import com.trendswhat.hypebe.studio.service.LocalRenditions;
import com.trendswhat.hypebe.studio.service.LocalStoryboards;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.ReferenceImages;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Entirely local. The browser sends a bounded inverse-depth grid, never an executable model, URL or file path. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class DepthVideoService {
	private final LocalRenditions copies;
	private final StudioTranscodeSlots slots;
	private final StudioFiles files;
	private final LocalMovie movie;

	public DepthVideoService(LocalRenditions copies, StudioTranscodeSlots slots, StudioFiles files, LocalMovie movie) {
		this.copies = copies;
		this.slots = slots;
		this.files = files;
		this.movie = movie;
	}

	public Plan info(UUID id, long owner, String csrf) {
		var job = copies.eligible(id, owner);
		var scenes = new ArrayList<Scene>();
		for (var cut : job.script().cuts()) {
			scenes.add(new Scene(scenes.size(), cut.title(), cut.endSecond() - cut.startSecond(),
					cut.photo().origin() == Studio.PhotoOrigin.UPLOAD, PortraitCamera.available(cut.photo())));
		}
		return new Plan(job.generationRevision(), scenes, csrf);
	}

	private DepthCamera camera(UUID id, Studio.Job job, Request request, Grid grid) throws IOException {
		var photo = job.script().cuts().get(grid.index()).photo();
		var source = files.photo(id, photo);
		return new DepthCamera(ReferenceImages.portrait(source), grid.map(), request.path(), request.strength(), grid.index());
	}

	public byte[] preview(UUID id, long owner, Request body) throws IOException, InterruptedException {
		var job = copies.eligible(id, owner);
		body.verify(job, true);
		try (var permit = slots.acquire()) {
			var work = Files.createTempDirectory(files.video(id).getParent(), "motion-");
			try {
				DepthRenderer.single(work, camera(id, job, body, body.grids().getFirst()), 4, true, "check.mp4");
				return Files.readAllBytes(work.resolve("check.mp4"));
			} finally { MediaProcess.clear(work); }
		}
	}

	public Result create(UUID id, long owner, Request body) {
		body.verify(copies.eligible(id, owner), false);
		return render(id, owner, body.revision(), (target, job, file) -> {
			var work = Files.createTempDirectory(file.getParent(), "depth-");
			try {
				var original = new LocalRenditions.Original(job);
				var audio = copies.soundtrack(target, original);
				if (body.grids().size() == job.script().cuts().size()) {
					var ready = DepthRenderer.complete(work, job, audio, files.originalFootage(target), out -> {
						for (var grid : body.grids()) {
							var cut = job.script().cuts().get(grid.index());
							camera(target, job, body, grid).stream(out, (cut.endSecond() - cut.startSecond()) * 24, false);
						}
					});
					copies.publish(target, owner, original, ready);
				} else {
					var shots = renderSome(body, job, target, work);
					movie.compose(target, shots, audio,
							(ready, video) -> copies.publish(target, owner, original, ready));
				}
			} finally { clean(work); }
		});
	}

	public Result frame(UUID id, long owner, FramingRequest body) {
		body.verify(copies.eligible(id, owner));
		return render(id, owner, body.revision(), (target, job, file) -> {
			var shots = new ArrayList<LocalMovie.Shot>();
			for (var cut : job.script().cuts()) {
				int i = shots.size();
				var crop = body.views().stream().filter(view -> view.index() == i).findFirst().orElse(null);
				var source = files.photo(target, cut.photo());
				shots.add(new LocalMovie.Shot(source, false, cut.endSecond() - cut.startSecond(),
						LocalStoryboards.credit(cut.photo()), null, crop));
			}
			var original = new LocalRenditions.Original(job);
			var audio = copies.soundtrack(target, original);
			movie.compose(target, shots, audio, EditorResolution.FHD,
					(ready, video) -> copies.publish(target, owner, original, ready));
		});
	}

	@FunctionalInterface private interface Render {
		void compose(UUID target, Studio.Job job, Path file) throws IOException, InterruptedException;
	}

	private Result render(UUID id, long owner, String revision, Render action) {
		var target = UUID.randomUUID();
		var file = files.video(target);
		boolean staged = false;
		try (var permit = slots.acquire()) {
			copies.reserve(owner, target);
			var job = copies.stage(id, owner, target, revision);
			staged = true;
			action.compose(target, job, file);
			return new Result(target, id);
		} catch (IOException error) {
			throw new DomainException(DomainException.Reason.PROCESSING_FAILED, "Check source files", error);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		} finally {
			copies.release(owner, target);
			if (staged && !Files.isRegularFile(file)) clean(file.getParent());
		}
	}

	private ArrayList<LocalMovie.Shot> renderSome(Request body, Studio.Job job, UUID target, Path work)
			throws IOException, InterruptedException {
		var shots = new ArrayList<LocalMovie.Shot>();
		for (var cut : job.script().cuts()) {
			int i = shots.size();
			int seconds = cut.endSecond() - cut.startSecond();
			var grid = body.grids().stream().filter(g -> g.index() == i).findFirst().orElse(null);
			var source = files.photo(target, cut.photo());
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
		try { MediaProcess.clear(work); } catch (IOException ignored) {}
	}
}
