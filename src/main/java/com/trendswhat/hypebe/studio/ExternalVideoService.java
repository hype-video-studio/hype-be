package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.ExternalVideoJobs.*;
import static com.trendswhat.hypebe.studio.ExternalVideoPlan.conflict;

/** One explicit step per request. No scheduled worker can submit a paid clip. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class ExternalVideoService {
	private final ExternalVideoJobs jobs;
	private final StudioFiles files;
	private final GeminiOmniVideoModel model;
	private final LocalMovie movie;
	private final StudioTranscodeSlots slots;

	ExternalVideoService(ExternalVideoJobs jobs, StudioFiles files, GeminiOmniVideoModel model,
			LocalMovie movie, StudioTranscodeSlots slots) {
		this.jobs = jobs;
		this.files = files;
		this.model = model;
		this.movie = movie;
		this.slots = slots;
	}

	Status advance(Job job, long owner, String secret) {
		if (!job.snapshot().consent().model().supported()) throw conflict();
		try {
			return switch (job.phase()) {
				case READY -> submit(job, owner, new GeminiOmniVideoModel.Key(secret));
				case WAITING -> receive(job, owner, new GeminiOmniVideoModel.Key(secret));
				case ASSEMBLE -> compose(job, owner);
				default -> throw conflict();
			};
		} catch (GeminiOmniVideoModel.Unauthorized invalid) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
	}

	Status keepFinished(Job job, long owner) {
		if (!job.snapshot().consent().model().supported() || job.position() < 1 || job.position() >= job.snapshot().chosen().size()
				|| !job.phase().active() || job.phase().locked() || job.phase() == Phase.ASSEMBLE) throw conflict();
		return jobs.move(job, owner, Phase.ASSEMBLE, job.position(), job.ticket(), null).view();
	}

	byte[] reference(Job job, int index) {
		if (!job.phase().active() || !job.snapshot().consent().cuts().contains(index)) throw conflict();
		var cut = job.snapshot().script().cuts().get(index);
		try {
			return StudioFiles.portraitJpeg(files.photo(job.id(), index, cut.photo()));
		} catch (IOException | RuntimeException invalid) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
	}

	Status close(Job job, long owner) {
		if (!job.phase().active() || (job.phase().locked() && job.snapshot().consent().model().supported())) throw conflict();
		var closed = jobs.move(job, owner, Phase.CLOSED, job.position(), job.ticket(), job.error());
		clearStaging(closed);
		return closed.view();
	}

	private Status submit(Job job, long owner, GeminiOmniVideoModel.Key key) {
		var selected = job.snapshot().chosen().get(job.position());
		byte[] jpeg = reference(job, selected.index());
		var request = new GeminiOmniVideoModel.Request(new GeminiOmniVideoModel.Instructions(selected.prompt(), jpeg),
				new GeminiOmniVideoModel.Options(job.snapshot().consent().model(), selected.billableSeconds()), key);
		var sending = jobs.move(job, owner, Phase.SUBMITTING, job.position(), null, null);
		String ticket;
		try {
			ticket = model.call(request).getResult().getOutput();
		} catch (GeminiOmniVideoModel.Unauthorized invalid) {
			// A new key or another quota attempt requires a new explicit action.
			return jobs.move(sending, owner, Phase.READY, job.position(), null, "CHECK_KEY").view();
		} catch (GeminiOmniVideoModel.Quota limited) {
			return jobs.move(sending, owner, Phase.READY, job.position(), null, "QUOTA").view();
		} catch (GeminiOmniVideoModel.Rejected rejected) {
			return fail(sending, owner, "REJECTED");
		} catch (RuntimeException lost) {
			return jobs.move(sending, owner, Phase.UNKNOWN, job.position(), null, "CONFIRM_RECEIPT").view();
		}
		return jobs.move(sending, owner, Phase.WAITING, job.position(), ticket, null).view();
	}

	private Path clip(Job job, int index) {
		return files.video(job.id()).resolveSibling("external-" + index + ".mp4");
	}

	private Path incoming(Job job, int index) {
		return files.video(job.id()).resolveSibling(".download-" + index + ".tmp");
	}

	private Status receive(Job job, long owner, GeminiOmniVideoModel.Key key) {
		var checking = jobs.move(job, owner, Phase.POLLING, job.position(), job.ticket(), null);
		var selected = job.snapshot().chosen().get(job.position());
		var output = clip(job, selected.index());
		Path work = null;
		try {
			work = Files.createTempDirectory(output.getParent(), "receive-");
			// Keep one private, complete download when another local render holds the encoder.
			// Never hold the encoder during network I/O, and never persist a signed URL.
			Path cached = incoming(job, selected.index());
			if (!Files.isRegularFile(cached)) {
				model.retrieve(job.ticket(), key, work.resolve("download"));
				Files.move(work.resolve("download"), cached, StandardCopyOption.ATOMIC_MOVE);
			}
			if (!slots.tryAcquire()) return retry(checking, owner, null);
			try {
				Files.move(cached, work.resolve("clip.mp4"), StandardCopyOption.ATOMIC_MOVE);
				// Normalize timebase and discard the remote audio before using local music.
				var grid = job.snapshot().consent().model().grid;
				var dimensions = grid.width + ":" + grid.height;
				StudioFiles.run(work, List.of("ffmpeg", "-v", "error", "-nostdin", "-protocol_whitelist", "file,pipe",
						"-threads", "2", "-f", "mov", "-i", "clip.mp4", "-an", "-sn", "-dn", "-map", "0:v:0",
						"-vf", timing(selected) + "scale=" + dimensions + ":force_original_aspect_ratio=increase,crop=" + dimensions + ",setsar=1",
						"-frames:v", Integer.toString(24 * selected.seconds()), "-threads:v", "2",
						"-c:v", "libx264", "-preset", "veryfast", "-crf", "17", "-pix_fmt", "yuv420p", "ready.mp4"), 60);
				StudioFiles.run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0",
						"-show_entries", "stream=nb_frames", "-of", "csv=p=0", "ready.mp4"), 12);
				if (!Files.readString(work.resolve("process.out")).strip().equals(Integer.toString(24 * selected.seconds())))
					throw new IOException("Incomplete video");
				Files.move(work.resolve("ready.mp4"), output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} finally { slots.release(); }
		} catch (GeminiOmniVideoModel.NotReady pending) {
			return retry(checking, owner, null);
		} catch (GeminiOmniVideoModel.Unauthorized unauthorized) {
			return retry(checking, owner, "CHECK_KEY");
		} catch (GeminiOmniVideoModel.Quota limited) {
			return retry(checking, owner, "QUOTA");
		} catch (GeminiOmniVideoModel.Rejected rejected) {
			return fail(checking, owner, "RESULT_REJECTED");
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			return retry(checking, owner, "POLL_FAILED");
		} catch (IOException | RuntimeException failed) {
			return retry(checking, owner, "POLL_FAILED");
		} finally {
			if (work != null) try { StudioFiles.clear(work); } catch (IOException ignored) {}
		}
		int next = job.position() + 1;
		Phase phase = next == job.snapshot().chosen().size() ? Phase.ASSEMBLE : Phase.READY;
		return jobs.move(checking, owner, phase, next, null, null).view();
	}

	static String timing(ExternalVideoPlan.Cut cut) {
		return cut.seconds() > cut.billableSeconds()
				? "settb=1/24000,setpts=(PTS-STARTPTS)*" + cut.seconds() + "/" + cut.billableSeconds() + ","
					+ "tpad=stop_mode=clone:stop_duration=0.5,framerate=fps=24,"
				: "fps=24,tpad=stop_mode=clone:stop_duration=0.5,";
	}

	private Status retry(Job checking, long owner, String code) {
		return jobs.move(checking, owner, Phase.WAITING, checking.position(), checking.ticket(), code).view();
	}

	private Status fail(Job job, long owner, String code) {
		if (job.position() > 0) return jobs.move(job, owner, Phase.PARTIAL, job.position(), job.ticket(), code).view();
		var failed = jobs.move(job, owner, Phase.FAILED, 0, job.ticket(), code);
		clearStaging(failed);
		return failed.view();
	}

	private Status compose(Job job, long owner) {
		if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			var active = jobs.move(job, owner, Phase.COMPOSING, job.position(), null, null);
			var snapshot = job.snapshot();
			var shots = new ArrayList<LocalMovie.Shot>();
			var received = snapshot.consent().cuts().subList(0, job.position());
			for (var cut : snapshot.script().cuts()) {
				int index = shots.size();
				var photo = cut.photo();
				boolean external = received.contains(index);
				var source = external ? clip(job, index) : files.photo(job.id(), index, photo);
				shots.add(new LocalMovie.Shot(source, external, cut.endSecond() - cut.startSecond(), LocalStoryboards.credit(photo)));
			}
			var music = snapshot.audioUpload() == null ? null : files.audio(job.id(), snapshot.audioUpload());
			try {
				movie.compose(job.id(), shots, music, snapshot.consent().model().grid,
						(ready, target) -> jobs.publish(active, owner, ready, target));
			} catch (IOException | InterruptedException | RuntimeException failed) {
				if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
				return jobs.move(active, owner, Phase.ASSEMBLE, job.position(), null, "RENDER_FAILED").view();
			}
			for (var cut : snapshot.chosen()) {
				try { Files.deleteIfExists(clip(job, cut.index())); } catch (IOException ignored) {}
				try { Files.deleteIfExists(incoming(job, cut.index())); } catch (IOException ignored) {}
			}
			return jobs.load(job.source(), job.id(), owner).view();
		} finally { slots.release(); }
	}

	private void clearStaging(Job job) {
		try { StudioFiles.clear(files.video(job.id()).getParent()); } catch (IOException ignored) {}
	}
}
