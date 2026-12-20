package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.annotation.PreDestroy;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Only one local diffusion job at a time. The process and GPU slot belong to this application. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class WanVideoJobs {
	record Scene(int index, String title, int seconds, boolean available) {}
	record Direction(Integer index, String motion) {}
	record Selection(UUID requestId, String revision, WanVideoModel.Profile profile, List<Integer> cuts, String motion,
			Boolean enhance, List<Direction> directions, Boolean stabilize, Integer areaTop) {
		private static boolean valid(String text) {
			return text != null && !text.isBlank() && text.length() <= 400;
		}

		String motionAt(int index) {
			int position = cuts.indexOf(index);
			if (position < 0) throw new IllegalArgumentException("Shot not selected");
			return (directions == null ? motion : directions.get(position).motion()).strip();
		}

		void verify(Studio.Job original) {
			if (requestId == null || profile == null || cuts == null || cuts.isEmpty()
					|| cuts.size() > Studio.MAX_CUTS) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			if (Boolean.TRUE.equals(stabilize) && !Boolean.TRUE.equals(enhance))
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			if (profile == WanVideoModel.Profile.STAGED_FHD_AREA && areaTop == null)
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			if (areaTop != null && (!MotionArea.valid(areaTop) || cuts.size() != 1 ||
					!Boolean.TRUE.equals(enhance) || Boolean.TRUE.equals(stabilize) ||
					(profile != WanVideoModel.Profile.STAGED && profile != WanVideoModel.Profile.CINEMA &&
							profile != WanVideoModel.Profile.STAGED_FHD_AREA)))
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			if (directions == null) {
				if (!valid(motion)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			} else {
				if (motion != null || directions.size() != cuts.size()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
				for (int i = 0; i < cuts.size(); i++) {
					var direction = directions.get(i);
					if (direction == null || direction.index() == null || !direction.index().equals(cuts.get(i))
							|| !valid(direction.motion())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
				}
			}
			if (!original.generationRevision().equals(revision)) throw conflict();
			int last = -1;
			for (Integer i : cuts) {
				if (i == null || i <= last || i >= original.script().cuts().size() ||
						original.script().cuts().get(i).photo().url().startsWith("urn:hype:card:")) throw conflict();
				last = i;
			}
		}
	}

	record ShotTime(int index, long generationMillis, long finishingMillis, boolean enhanced, boolean stabilized) {
		private static ShotTime stop(int index, long start, long generated, boolean enhanced, boolean stabilized) {
			return new ShotTime(index, TimeUnit.NANOSECONDS.toMillis(generated - start),
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - generated), enhanced, stabilized);
		}
	}
	record Status(UUID id, UUID requestId, WanVideoModel.Profile profile, String phase, int finished,
			List<Integer> cuts, long started, boolean active, boolean enhancementRequested, int enhanced,
			Long elapsedMillis, List<ShotTime> shotTimes, boolean stabilizationRequested, Integer areaTop,
			@JsonInclude(JsonInclude.Include.NON_NULL) UUID projectId) {}
	private record Source(UUID id, long owner) {}
	private static final class Task {
		final Source source;
		final UUID id = UUID.randomUUID();
		final UUID request;
		final WanVideoModel.Profile profile;
		final long started = System.currentTimeMillis();
		final long startNanos = System.nanoTime();
		final AtomicBoolean cancelled = new AtomicBoolean();
		final List<Integer> cuts;
		volatile String phase = "START";
		final boolean enhancementRequested;
		final boolean stabilizationRequested;
		final Integer areaTop;
		final List<ShotTime> shotTimes = new ArrayList<>();
		Long elapsedMillis;
		Task(Source source, Selection selection) {
			this.source = source;
			request = selection.requestId();
			profile = selection.profile();
			cuts = List.copyOf(selection.cuts());
			enhancementRequested = Boolean.TRUE.equals(selection.enhance());
			stabilizationRequested = Boolean.TRUE.equals(selection.stabilize());
			areaTop = selection.areaTop();
		}

		int enhanced() {
			return (int) shotTimes.stream().filter(ShotTime::enhanced).count();
		}

		Status view(boolean active) {
			String stage = active && cancelled.get() ? "STOPPING" : phase;
			return new Status(id, request, profile, stage, shotTimes.size(), cuts, started, active, enhancementRequested,
					enhanced(), elapsedMillis, List.copyOf(shotTimes), stabilizationRequested, areaTop,
					"COMPLETE".equals(stage) || "PARTIAL".equals(stage) ? source.id() : null);
		}
	}

	private final WanVideoModel model;
	private final StudioFiles files;
	private final LocalMovie movie;
	private final LocalRenditions copies;
	private final StudioTranscodeSlots slots;
	private final LinkedHashMap<Source, Task> recent = new LinkedHashMap<>();
	private Task current;

	WanVideoJobs(WanVideoModel model, StudioFiles files, LocalMovie movie, LocalRenditions copies, StudioTranscodeSlots slots) {
		this.model = model;
		this.files = files;
		this.movie = movie;
		this.copies = copies;
		this.slots = slots;
	}

	private static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }

	synchronized Status latest(UUID id, long owner) {
		var task = recent.get(new Source(id, owner));
		return task == null ? null : task.view(task == current);
	}

	Status start(UUID source, long owner, Selection selection) {
		var project = new Source(source, owner);
		var original = copies.eligible(source, owner);
		synchronized (this) {
			var previous = recent.get(project);
			if (previous != null && previous.request.equals(selection.requestId())) return previous.view(previous == current);
			if (current != null) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		}
		selection.verify(original);
		var machine = model.inspect();
		if (!machine.profiles().contains(selection.profile()) ||
				(Boolean.TRUE.equals(selection.enhance()) && !machine.enhancement()) ||
				(Boolean.TRUE.equals(selection.stabilize()) && !machine.cameraLock()) ||
				(selection.areaTop() != null && !machine.motionArea())) {
			throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
		}
		Task task = new Task(project, selection);
		synchronized (this) {
			var previous = recent.get(project);
			if (previous != null && previous.request.equals(selection.requestId())) return previous.view(previous == current);
			if (current != null) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
			current = task;
			recent.remove(project);
			recent.put(project, task);
			if (recent.size() > 64) recent.pollFirstEntry();
			Thread.ofVirtual().name("local-wan").start(() -> run(task, selection));
			return task.view(true);
		}
	}

	synchronized Status cancel(UUID source, long owner, UUID id) {
		if (current == null || !current.id.equals(id) || !current.source.equals(new Source(source, owner))
				|| current.phase.equals("ASSEMBLE")) throw conflict();
		current.cancelled.set(true);
		return current.view(true);
	}

	@PreDestroy synchronized void shutdown() {
		if (current != null) current.cancelled.set(true);
	}

	private void run(Task task, Selection selection) {
		String result = "FAILED";
		Path work = null;
		boolean staged = false;
		try {
			var job = copies.stage(task.source.id(), task.source.owner(), task.id, selection.revision());
			staged = true;
			work = Files.createTempDirectory(files.video(task.id).getParent(), "wan-");
			for (int index : task.cuts) {
				if (task.cancelled.get()) break;
				try {
					var shot = receive(task, selection, job, index, work);
					if (shot == null) break;
					synchronized (this) { task.shotTimes.add(shot); }
				} catch (WanVideoModel.Busy unavailable) {
					result = "BUSY";
					break;
				} catch (IOException | RuntimeException failure) {
					break;
				}
			}
			if (task.cancelled.get()) result = "CANCELLED";
			if (!task.shotTimes.isEmpty()) {
				synchronized (this) {
					task.phase = "ASSEMBLE";
					task.cancelled.set(false);
				}
				assemble(task, job, work);
				result = task.shotTimes.size() == task.cuts.size() ? "COMPLETE" : "PARTIAL";
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException | IOException failed) {
			result = "FAILED";
		} finally {
			if (work != null) clean(work);
			if (staged && !Files.isRegularFile(files.video(task.id))) clean(files.video(task.id).getParent());
			synchronized (this) {
				task.elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - task.startNanos);
				task.phase = result;
				current = null;
			}
		}
	}

	private static void clean(Path folder) {
		try { StudioFiles.clear(folder); } catch (IOException ignored) {}
	}

	private ShotTime receive(Task task, Selection selection, Studio.Job job, int index, Path work)
			throws IOException, InterruptedException {
		var cut = job.script().cuts().get(index);
		var photo = files.photo(task.id, index, cut.photo());
		var background = task.areaTop == null ? null : StudioFiles.portraitReference(photo);
		boolean fullWidth = task.profile == WanVideoModel.Profile.STAGED_FHD_AREA;
		var image = task.areaTop == null ? StudioFiles.motionInput(photo) :
				fullWidth ? MotionArea.fullWidth(background, task.areaTop) : MotionArea.extract(background, task.areaTop);
		var framing = task.areaTop == null ? "Realistic vertical travel film, stable geometry, natural light. " :
				fullWidth ? "Photorealistic observational travel video. Fixed tripod, no cuts. " :
				"Realistic travel footage, fixed camera and natural light. ";
		var request = new WanVideoModel.Request(
				new WanVideoModel.Instructions(framing + selection.motionAt(index), image),
				new WanVideoModel.Options(task.profile, ThreadLocalRandom.current().nextLong(0, 1L << 48)),
				phase -> task.phase = phase, task.cancelled);
		var source = work.resolve("shot.mp4");
		task.phase = "START";
		long start = System.nanoTime();
		var clip = model.call(request).getResult().getOutput();
		long generated = System.nanoTime();
		if (task.cancelled.get()) return null;
		int seconds = cut.endSecond() - cut.startSecond();
		if (task.enhancementRequested) {
			task.phase = "ENHANCE";
			var reference = task.stabilizationRequested ? StudioFiles.portraitReference(photo) : background;
			var output = model.enhance(request, clip, seconds, reference, task.areaTop);
			if (task.cancelled.get()) return null;
			if (output != null) {
				Files.write(work.resolve("shot-" + index + ".mp4"), output.data());
				return ShotTime.stop(index, start, generated, true, output.stabilized());
			}
		}
		task.phase = "TIMING";
		Files.write(source, clip);
		if (task.areaTop != null) MotionArea.cover(background, task.areaTop, work.resolve("still.png"));
		StudioFiles.run(work, timing(task.profile.frames, seconds, index, task.areaTop, fullWidth), Math.max(100, seconds * 6));
		Files.deleteIfExists(source);
		return task.cancelled.get() ? null : ShotTime.stop(index, start, generated, false, false);
	}

	// Spread the samples over the original cut. Interpolate before scaling to the editing size.
	static List<String> timing(int frames, int seconds, int index) {
		return timing(frames, seconds, index, null);
	}

	static List<String> timing(int frames, int seconds, int index, Integer areaTop) {
		return timing(frames, seconds, index, areaTop, false);
	}

	static List<String> timing(int frames, int seconds, int index, Integer areaTop, boolean fullWidth) {
		if (fullWidth && (areaTop == null || frames != WanVideoModel.Profile.STAGED_FHD_AREA.frames))
			throw new IllegalArgumentException("Invalid full-width shot");
		var filters = "settb=1/24000,setpts=N*" + seconds + "/(" + (frames - 1) + "*TB),"
				+ "tpad=stop_mode=clone:stop_duration=0.5,"
				+ "minterpolate=fps=24:mi_mode=mci:mc_mode=obmc:me_mode=bidir:me=hexbs:mb_size=8:search_param=8:vsbmc=1,";
		var args = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-filter_threads", "2",
				"-protocol_whitelist", "file,pipe", "-threads", "2", "-f", "mov", "-i", "shot.mp4"));
		if (areaTop == null) {
			args.addAll(List.of("-map", "0:v:0", "-vf",
					filters + "scale=720:1280:force_original_aspect_ratio=increase:flags=lanczos,crop=720:1280,setsar=1"));
		} else {
			if (!MotionArea.valid(areaTop)) throw new IllegalArgumentException("Invalid motion area");
			var fit = fullWidth ? "crop=1080:612:" + MotionArea.PAD_X + ":" + MotionArea.PAD_Y + ","
					: "scale=1080:612:flags=lanczos,";
			args.addAll(List.of("-filter_complex_threads", "2", "-protocol_whitelist", "file,pipe", "-threads", "1",
					"-i", "still.png", "-filter_complex", "[0:v]" + filters + fit
					+ "setsar=1,pad=1080:1920:0:" + areaTop + "[shot];[shot][1:v]overlay=0:0[out]", "-map", "[out]"));
		}
		args.addAll(List.of("-an", "-sn", "-dn", "-frames:v", Integer.toString(seconds * 24),
				"-threads:v", "2", "-c:v", "libx264", "-preset", "veryfast", "-crf", "16",
				"-pix_fmt", "yuv420p", "shot-" + index + ".mp4"));
		return args;
	}

	private void assemble(Task task, Studio.Job job, Path work) throws IOException, InterruptedException {
		long deadline = System.nanoTime() + java.time.Duration.ofMinutes(3).toNanos();
		while (!slots.tryAcquire()) {
			if (System.nanoTime() > deadline) throw new IOException("Video encoder unavailable");
			Thread.sleep(300);
		}
		try {
			var shots = new ArrayList<LocalMovie.Shot>();
			var ready = task.cuts.subList(0, task.shotTimes.size());
			for (var cut : job.script().cuts()) {
				int i = shots.size();
				var image = cut.photo();
				boolean animated = ready.contains(i);
				var input = animated ? work.resolve("shot-" + i + ".mp4") : files.photo(task.id, i, image);
				shots.add(new LocalMovie.Shot(input, animated, cut.endSecond() - cut.startSecond(), LocalStoryboards.credit(image)));
			}
			var audio = job.audioUpload() == null ? null : files.audio(task.id, job.audioUpload());
			var label = task.profile.model + (ready.size() < task.cuts.size() ? " 일부" : "");
			movie.compose(task.id, shots, audio,
					task.enhanced() > 0 || task.areaTop != null ? EditorResolution.FHD : EditorResolution.HD,
					(staged, target) -> copies.publish(task.id, task.source.owner(), new LocalRenditions.Original(job), staged));
		} finally { slots.release(); }
	}
}
