package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.MediaProcess;

import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;

public final class EditorFrames {
	private EditorFrames() {}

	private static String sourceStamp(Path source) throws IOException {
		return Studio.digest((source.getFileName() + ":" + Files.size(source) + ":" + Files.getLastModifiedTime(source))
				.getBytes(StandardCharsets.UTF_8));
	}

	public static Path framePath(Path source, int frame) throws IOException {
		return source.resolveSibling("editor-frame-" + sourceStamp(source) + "-" + frame + ".jpg");
	}

	// One image per source, sampled once per second. A split or reorder only changes the
	// displayed crop, so seeking through a project never launches a process per thumbnail.
	public static Path filmstripPath(Path source) throws IOException {
		return source.resolveSibling("editor-strip-v1-" + sourceStamp(source) + ".jpg");
	}

	public static void filmstrip(Path source, Path output) throws IOException, InterruptedException {
		if (Files.isRegularFile(output)) return;
		var work = Files.createTempDirectory(output.getParent(), "editor-strip-");
		try {
			run(work, List.of("ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i", source.toString(),
					"-an", "-filter_threads", "1", "-vf", "fps=1,scale=112:200,crop=112:96,tile=" + Studio.TOTAL_SECONDS + "x1",
					"-frames:v", "1", "-threads:v", "1", "-q:v", "3", "-update", "1", "strip.jpg"), 25);
			var jpeg = work.resolve("strip.jpg");
			if (!Files.isRegularFile(jpeg) || Files.size(jpeg) == 0) throw new IOException("Filmstrip is unavailable");
			Files.move(jpeg, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			clear(work);
		}
	}

	public static List<Integer> sceneChanges(Path source) throws IOException, InterruptedException {
		var cached = source.resolveSibling("editor-scenes-v1-" + sourceStamp(source) + ".txt");
		if (!Files.isRegularFile(cached)) {
			var work = Files.createTempDirectory(source.getParent(), "editor-scenes-");
			try {
				run(work, List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-threads", "1",
						"-i", source.toString(), "-an", "-filter_threads", "1",
						"-vf", "scale=160:284,scdet=threshold=10,metadata=mode=print:key=lavfi.scd.time:file=scenes.txt",
						"-f", "null", "-"), 25);
				var data = work.resolve("scenes.txt");
				Files.move(data, cached, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} finally {
				clear(work);
			}
		}
		var key = "lavfi.scd.time=";
		return Files.readAllLines(cached).stream().filter(line -> line.startsWith(key))
				.map(line -> Double.parseDouble(line.substring(key.length())))
				.filter(Double::isFinite)
				.map(time -> (int) Math.round(time * StudioTimeline.FRAMES_PER_SECOND))
				.filter(frame -> frame > 0 && frame < StudioTimeline.TOTAL_FRAMES).distinct().sorted().toList();
	}

	public static void extract(Path source, int frame, Path output) throws IOException, InterruptedException {
		if (Files.isRegularFile(output)) return;
		var work = Files.createTempDirectory(output.getParent(), "editor-frame-");
		try {
			int second = frame / StudioTimeline.FRAMES_PER_SECOND;
			int offset = frame % StudioTimeline.FRAMES_PER_SECOND;
			run(work, List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-threads", "1",
					"-ss", Integer.toString(second), "-i", source.toString(), "-an", "-filter_threads", "1",
					"-vf", "trim=start_frame=" + offset + ":end_frame=" + (offset + 1) + ",scale=360:640",
					"-frames:v", "1", "-threads:v", "1", "-q:v", "3", "-update", "1", "frame.jpg"), 15);
			var jpeg = work.resolve("frame.jpg");
			if (!Files.isRegularFile(jpeg) || Files.size(jpeg) == 0) throw new IOException("Source frame is unavailable");
			Files.move(jpeg, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			clear(work);
		}
	}
}
