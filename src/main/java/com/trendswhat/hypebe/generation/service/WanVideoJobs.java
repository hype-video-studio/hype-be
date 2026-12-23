package com.trendswhat.hypebe.generation.service;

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

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.generation.domain.MotionArea;
import com.trendswhat.hypebe.generation.domain.WanDevice;
import com.trendswhat.hypebe.generation.domain.WanVideo.Scene;
import com.trendswhat.hypebe.generation.domain.WanVideo.Selection;
import com.trendswhat.hypebe.generation.domain.WanVideo.ShotTime;
import com.trendswhat.hypebe.generation.domain.WanVideo.Status;
import com.trendswhat.hypebe.generation.dto.WanVideoDtos.Menu;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.LocalMovie;
import com.trendswhat.hypebe.studio.service.LocalRenditions;
import com.trendswhat.hypebe.studio.service.LocalStoryboards;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.ReferenceImages;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Only one local diffusion job at a time. The process and GPU slot belong to this application. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class WanVideoJobs {
	private record Source(UUID id, long owner) {}
	private static final class Task {
		final Source source;
		final UUID id = UUID.randomUUID();
		final UUID request;
		final WanDevice.Profile profile;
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

	public Menu inspect(UUID id, long owner, String csrf) {
		var project = copies.eligible(id, owner);
		var cuts = project.script().cuts();
		var scenes = java.util.stream.IntStream.range(0, cuts.size()).mapToObj(i -> {
			var cut = cuts.get(i);
			return new Scene(i, cut.title(), cut.endSecond() - cut.startSecond(),
					!cut.photo().titleCard());
		}).toList();
		return new Menu(project.generationRevision(), scenes, model.inspect(), latest(id, owner), csrf);
	}

	public synchronized Status latest(UUID id, long owner) {
		var task = recent.get(new Source(id, owner));
		return task == null ? null : task.view(task == current);
	}

	public Status start(UUID source, long owner, Selection selection) {
		var project = new Source(source, owner);
		var original = copies.eligible(source, owner);
		synchronized (this) {
			var previous = recent.get(project);
			if (previous != null && previous.request.equals(selection.requestId())) return previous.view(previous == current);
			if (current != null) throw DomainException.limitReached();
		}
		selection.verify(original);
		var machine = model.inspect();
		if (!machine.profiles().contains(selection.profile()) ||
				(Boolean.TRUE.equals(selection.enhance()) && !machine.enhancement()) ||
				(Boolean.TRUE.equals(selection.stabilize()) && !machine.cameraLock()) ||
				(selection.areaTop() != null && !machine.motionArea())) {
			throw new DomainException(DomainException.Reason.REQUIREMENTS_CHANGED);
		}
		Task task = new Task(project, selection);
		synchronized (this) {
			var previous = recent.get(project);
			if (previous != null && previous.request.equals(selection.requestId())) return previous.view(previous == current);
			if (current != null) throw DomainException.limitReached();
			copies.reserve(owner, task.id);
			current = task;
			recent.remove(project);
			recent.put(project, task);
			if (recent.size() > 64) recent.pollFirstEntry();
			Thread.ofVirtual().name("local-wan").start(() -> run(task, selection));
			return task.view(true);
		}
	}

	public synchronized Status cancel(UUID source, long owner, UUID id) {
		if (current == null || !current.id.equals(id) || !current.source.equals(new Source(source, owner))
				|| current.phase.equals("ASSEMBLE")) throw DomainException.conflict();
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
			copies.release(task.source.owner(), task.id);
		}
	}

	private static void clean(Path folder) {
		try { MediaProcess.clear(folder); } catch (IOException ignored) {}
	}

	private ShotTime receive(Task task, Selection selection, Studio.Job job, int index, Path work)
			throws IOException, InterruptedException {
		var cut = job.script().cuts().get(index);
		var photo = files.photo(task.id, cut.photo());
		var background = task.areaTop == null ? null : ReferenceImages.portraitReference(photo);
		boolean fullWidth = task.profile == WanDevice.Profile.STAGED_FHD_AREA;
		var image = task.areaTop == null ? ReferenceImages.motionInput(photo) :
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
			var reference = task.stabilizationRequested ? ReferenceImages.portraitReference(photo) : background;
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
		MediaProcess.run(work, timing(task.profile.frames, seconds, index, task.areaTop, fullWidth), Math.max(100, seconds * 6));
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
		if (fullWidth && (areaTop == null || frames != WanDevice.Profile.STAGED_FHD_AREA.frames))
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
		try (var permit = slots.awaitEncoder()) {
			var shots = new ArrayList<LocalMovie.Shot>();
			var ready = task.cuts.subList(0, task.shotTimes.size());
			for (var cut : job.script().cuts()) {
				int i = shots.size();
				var image = cut.photo();
				boolean animated = ready.contains(i);
				var input = animated ? work.resolve("shot-" + i + ".mp4") : files.photo(task.id, image);
				shots.add(new LocalMovie.Shot(input, animated, cut.endSecond() - cut.startSecond(), LocalStoryboards.credit(image)));
			}
			var original = new LocalRenditions.Original(job);
			var audio = copies.soundtrack(task.id, original);
			movie.compose(task.id, shots, audio,
					task.enhanced() > 0 || task.areaTop != null ? EditorResolution.FHD : EditorResolution.HD,
					(staged, target) -> copies.publish(task.id, task.source.owner(), original, staged));
		}
	}
}
