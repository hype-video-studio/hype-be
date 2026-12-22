package com.trendswhat.hypebe.studio.service;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.domain.Studio;

public final class MediaProcess {
	private MediaProcess() {}

	public static void clear(Path work) throws IOException {
		try (var paths = Files.list(work)) {
			for (var path : paths.toList()) Files.deleteIfExists(path);
		}
		Files.deleteIfExists(work);
	}

	public static void run(Path work, List<String> command, int timeout) throws IOException, InterruptedException {
		var process = new ProcessBuilder(command).directory(work.toFile())
				.redirectOutput(work.resolve("process.out").toFile())
				.redirectError(work.resolve("process.err").toFile()).start();
		try {
			if (!process.waitFor(timeout, TimeUnit.SECONDS) || process.exitValue() != 0) {
				throw new IOException(command.getFirst() + " could not process the video");
			}
		} finally {
			if (process.isAlive()) process.destroyForcibly();
		}
	}

	public static void validateEditorClock(Path work, Path video) throws IOException, InterruptedException {
		run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
				"packet=pts,dts,duration", "-of", "csv=p=0", video.toString()), 12);
		var packets = Files.readAllLines(work.resolve("process.out"));
		if (packets.size() != StudioTimeline.TOTAL_FRAMES) throw new IOException("Editor frame count changed");
		int ticksPerFrame = 12_288 / StudioTimeline.FRAMES_PER_SECOND;
		for (int frame = 0; frame < packets.size(); frame++) {
			int time = frame * ticksPerFrame;
			if (!packets.get(frame).equals(time + "," + time + "," + ticksPerFrame)) {
				throw new IOException("Editor frame timestamps changed");
			}
		}
	}

	static void validateOutput(Path work, Path video, boolean hasAudio) throws IOException, InterruptedException {
		validateOutput(work, video, hasAudio, EditorResolution.HD);
	}

	public static void validateOutput(Path work, Path video, boolean hasAudio, EditorResolution resolution)
			throws IOException, InterruptedException {
		validatePicture(work, video, resolution);
		run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a", "-show_entries",
				"stream=codec_name,duration", "-of", "default=noprint_wrappers=1", video.toString()), 12);
		var audio = Files.readAllLines(work.resolve("process.out"));
		if (hasAudio ? !audio.contains("codec_name=aac") || !durationMatches(audio) : !audio.isEmpty()) {
			throw new IOException("Unexpected video audio stream");
		}
	}

	public static void validatePicture(Path work, Path video) throws IOException, InterruptedException {
		validatePicture(work, video, EditorResolution.HD);
	}

	public static void validatePicture(Path work, Path video, EditorResolution resolution) throws IOException, InterruptedException {
		run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
				"stream=codec_name,width,height,r_frame_rate,nb_frames,duration", "-of", "default=noprint_wrappers=1",
				video.toString()), 12);
		var fields = Files.readAllLines(work.resolve("process.out"));
		if (!fields.containsAll(List.of("codec_name=h264", "width=" + resolution.width, "height=" + resolution.height, "r_frame_rate=24/1",
				"nb_frames=" + (Studio.TOTAL_SECONDS * 24))) || !durationMatches(fields)) {
			throw new IOException("Unexpected video format or duration");
		}
	}

	private static boolean durationMatches(List<String> fields) {
		for (var field : fields) {
			if (!field.startsWith("duration=")) continue;
			try {
				double length = Double.parseDouble(field.substring("duration=".length()));
				return Double.isFinite(length) && Math.abs(length - Studio.TOTAL_SECONDS) <= 0.1;
			} catch (NumberFormatException ex) {
				return false;
			}
		}
		return false;
	}

	public static Font prepareTitleFont(Path work) throws IOException, InterruptedException {
		run(work, List.of("fc-match", "-f", "%{file}", "Noto Serif CJK KR:lang=ko"), 10);
		var source = Path.of(Files.readString(work.resolve("process.out")).strip());
		if (!Files.isRegularFile(source)) throw new IOException("Korean title font is unavailable");
		try {
			var font = Font.createFonts(source.toFile())[0];
			if (font.canDisplayUpTo("한국관광공사 AI 영상화") != -1) {
				throw new IOException("Title font cannot render Korean");
			}
			Files.copy(source, work.resolve(TravelVideoTitles.FONT_FILE));
			return font;
		} catch (FontFormatException ex) {
			throw new IOException("Title font is invalid", ex);
		}
	}
}
