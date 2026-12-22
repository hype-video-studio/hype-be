package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.TravelVideoTitles;

import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.prepareTitleFont;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;
import static com.trendswhat.hypebe.studio.service.MediaProcess.validateEditorClock;
import static com.trendswhat.hypebe.studio.service.MediaProcess.validateOutput;
import static com.trendswhat.hypebe.studio.service.MediaProcess.validatePicture;
import static com.trendswhat.hypebe.studio.service.StudioFiles.fingerprint;

final class EditorExport {
	private EditorExport() {}

	public static String bindCaptions(StudioFiles files, UUID flow, String mixId, List<StudioTimeline.Caption> cues, boolean burn)
			throws IOException, InterruptedException {
		var captions = StudioTimeline.captions(cues);
		var format = burn ? "export-subtitles-v3" + cues : "export-sidecar-v1";
		var id = Studio.digest((format + "\n" + mixId + "\n" + captions).getBytes(StandardCharsets.UTF_8));
		var caption = files.editorCaptionFile(flow, id);
		var video = files.editorExport(flow, id);
		if (Files.isRegularFile(caption) && Files.isRegularFile(video)) return id;
		var work = Files.createTempDirectory(video.getParent(), "final-subtitles-");
		try {
			if (!Files.isRegularFile(caption)) {
				var staged = Files.writeString(work.resolve("captions.vtt"), captions);
				Files.move(staged, caption, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			if (!Files.isRegularFile(video)) {
				var source = files.editorExport(flow, mixId);
				if (burn) {
					var filters = TravelVideoTitles.subtitles(work, prepareTitleFont(work), cues);
					renderText(work, source, video, filters);
				} else {
					linkExport(video, source);
				}
			}
		} finally {
			clear(work);
		}
		return id;
	}

	private static void renderText(Path work, Path input, Path output, String filters)
			throws IOException, InterruptedException {
		var staged = work.resolve("formatted.mp4");
		var command = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i",
				input.toString(), "-filter_threads", "1", "-vf", "setpts=N/(24*TB)," + filters, "-map", "0:v:0",
				"-map", "0:a:0?", "-map_metadata", "0", "-c:a", "copy", "-c:v", "libx264", "-threads:v", "2",
				"-preset", "veryfast", "-bf", "0", "-pix_fmt", "yuv420p", "-video_track_timescale", "12288", "-movflags", "+faststart"));
		command.add(staged.toString());
		run(work, command, 100);
		validatePicture(work, staged);
		validateEditorClock(work, staged);
		Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}

	private static void linkExport(Path target, Path source) throws IOException {
		try {
			Files.createLink(target, source);
		} catch (java.nio.file.FileAlreadyExistsException ex) {
			if (!Files.isRegularFile(target)) throw ex;
		}
	}

	public static String mix(StudioFiles files, UUID flow, Path picture, StudioAudio.Arrangement edit, EditorResolution resolution)
			throws IOException, InterruptedException {
		return mix(files, flow, picture, edit, resolution, StudioTimeline.TOTAL_FRAMES, StudioTimeline.Canvas.PORTRAIT);
	}

	public static String mix(StudioFiles files, UUID flow, Path picture, StudioAudio.Arrangement edit, EditorResolution resolution,
			int frames, StudioTimeline.Canvas canvas) throws IOException, InterruptedException {
		var id = Studio.digest((fingerprint(picture) + "\n" + edit).getBytes(StandardCharsets.UTF_8));
		var output = files.editorExport(flow, id);
		if (Files.isRegularFile(output)) return id;
		if (edit.keepOriginal() && edit.clips().isEmpty()) {
			linkExport(output, picture);
			return id;
		}
		var work = Files.createTempDirectory(output.getParent(), "audio-mix-");
		try {
			var ffmpeg = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin",
					"-threads", "1", "-i", picture.toString()));
			var filters = new ArrayList<String>();
			var streams = new ArrayList<String>();
			if (edit.keepOriginal()) {
				run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=index",
						"-of", "csv=p=0", picture.toString()), 10);
				if (!Files.readString(work.resolve("process.out")).isBlank()) {
					filters.add("[0:a:0]aresample=48000,aformat=channel_layouts=stereo,asetpts=PTS-STARTPTS[original]");
					streams.add("[original]");
				}
			}
			int input = 1;
			for (var clip : edit.clips()) {
				if (clip.muted() || clip.volume() == 0) continue;
				ffmpeg.addAll(List.of("-threads", "1", "-i", files.editorAudio(flow, clip.mediaId()).toString()));
				long start = (long) clip.sourceInFrame() * StudioAudio.SAMPLES_PER_FRAME;
				long end = start + (long) clip.durationFrames() * StudioAudio.SAMPLES_PER_FRAME;
				long delay = (long) clip.startFrame() * StudioAudio.SAMPLES_PER_FRAME;
				var label = "[music" + input + "]";
				var fade = new StringBuilder();
				if (clip.fadeIn() > 0) {
					fade.append(",afade=t=in:ss=0:ns=").append(clip.fadeIn() * StudioAudio.SAMPLES_PER_FRAME);
				}
				if (clip.fadeOut() > 0) {
					fade.append(",afade=t=out:ss=").append((clip.durationFrames() - clip.fadeOut()) * StudioAudio.SAMPLES_PER_FRAME)
							.append(":ns=").append(clip.fadeOut() * StudioAudio.SAMPLES_PER_FRAME);
				}
				filters.add("[%d:a:0]atrim=start_sample=%d:end_sample=%d,asetpts=PTS-STARTPTS%s,volume=%s,adelay=%dS:all=1%s"
						.formatted(input, start, end, fade, Double.toString(clip.volume() / 100.0), delay, label));
				streams.add(label);
				input++;
			}
			var complete = streams.isEmpty() ? "anullsrc=r=48000:cl=stereo" : String.join("", streams)
					+ "amix=inputs=" + streams.size() + ":normalize=0:duration=longest";
			filters.add(complete + ",alimiter=limit=0.98:level=false:latency=true,apad,atrim=end_sample="
					+ frames * StudioAudio.SAMPLES_PER_FRAME + "[mix]");
			ffmpeg.addAll(List.of("-filter_complex_threads", "1", "-filter_complex", String.join(";", filters),
					"-map", "0:v:0", "-map", "[mix]", "-map_metadata", "0", "-c:v", "copy", "-threads:a", "1",
					"-c:a", "aac", "-movflags", "+faststart", "mixed.mp4"));
			run(work, ffmpeg, 60);
			var staged = work.resolve("mixed.mp4");
			validateOutput(work, staged, true, resolution, frames, canvas);
			Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return id;
		} finally {
			clear(work);
		}
	}
}
