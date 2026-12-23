package com.trendswhat.hypebe.generation.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.generation.domain.DepthCamera;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.LocalStoryboards;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.TravelVideoTitles;

/** Stream RGB directly to a local encoder. A 30 s project would otherwise need 2 GB of temporary raw frames. */
public final class DepthRenderer {
	@FunctionalInterface public interface Frames { void write(OutputStream out) throws IOException; }

	private static ArrayList<String> input(boolean preview) {
		return new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-filter_threads", "2",
				"-protocol_whitelist", "pipe", "-f", "rawvideo", "-pixel_format", "rgb24", "-video_size",
				preview ? "288x512" : "720x1280", "-framerate", preview ? "16" : "24", "-i", "pipe:0"));
	}

	public static void single(Path work, DepthCamera camera, int seconds, boolean preview, String name)
			throws IOException, InterruptedException {
		var command = input(preview);
		command.add("-an");
		encode(work, command, out -> camera.stream(out, preview ? 64 : seconds * 24, preview),
				preview ? "22" : "16", name);
	}

	// All cuts are projected in one pass. Keep local attribution and audio identical to the photo renderer.
	public static Path complete(Path work, Studio.Job job, Path audio, Path original, Frames frames) throws IOException, InterruptedException {
		var command = input(false);
		var credits = new ArrayList<String>();
		var cuts = job.script().cuts();
		for (int i = 0; i < cuts.size(); i++) {
			var cut = cuts.get(i);
			var text = LocalStoryboards.credit(cut.photo());
			if (text == null) continue;
			if (credits.isEmpty()) MediaProcess.prepareTitleFont(work);
			Files.writeString(work.resolve("source-" + i + ".txt"), text);
			credits.add("drawtext=fontfile=" + TravelVideoTitles.FONT_FILE
					+ ":textfile=source-" + i + ".txt:expansion=none:fontsize=16:"
					+ "fontcolor=white:box=1:boxcolor=black@0.55:boxborderw=6:x=30:y=h-70:"
					+ "enable='between(n," + cut.startSecond() * 24 + "," + (cut.endSecond() * 24 - 1) + ")'");
		}
		command.addAll(audioArguments(audio, original));
		if (!credits.isEmpty()) command.addAll(List.of("-vf", String.join(",", credits)));
		command.addAll(List.of("-t", "30", "-bf", "0", "-video_track_timescale", "12288"));
		encode(work, command, frames, "19", "ready.mp4");
		var staged = work.resolve("ready.mp4");
		MediaProcess.validatePicture(work, staged);
		MediaProcess.validateEditorClock(work, staged);
		return staged;
	}

	public static List<String> audioArguments(Path audio, Path original) {
		if (Files.isRegularFile(original)) {
			return List.of("-protocol_whitelist", "file,pipe", "-i", original.toString(),
					"-map", "0:v:0", "-map", "1:a:0?", "-c:a", "copy");
		}
		if (audio == null) return List.of("-an");
		return List.of("-protocol_whitelist", "file,pipe", "-stream_loop", "-1", "-i", audio.toString(),
				"-map", "0:v:0", "-map", "1:a:0", "-af", "atrim=duration=30,afade=t=out:st=29:d=1",
				"-c:a", "aac", "-ar", "48000", "-ac", "2", "-b:a", "160k");
	}

	private static void encode(Path work, List<String> args, Frames source, String crf, String name)
			throws IOException, InterruptedException {
		args.addAll(List.of("-c:v", "libx264", "-threads:v", "3", "-preset", "veryfast", "-crf", crf,
				"-pix_fmt", "yuv420p", "-movflags", "+faststart", name));
		var process = new ProcessBuilder(args).directory(work.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(work.resolve("encoder.err").toFile()).start();
		try {
			process.onExit().orTimeout(150, TimeUnit.SECONDS).exceptionally(error -> process.destroyForcibly());
			try (var out = process.getOutputStream()) { source.write(out); }
			if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) throw new IOException("Frame encode failed");
		} finally {
			if (process.isAlive()) process.destroyForcibly();
		}
	}

	private DepthRenderer() {}
}
