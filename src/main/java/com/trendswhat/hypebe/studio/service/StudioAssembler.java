package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.Studio;

import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.prepareTitleFont;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;
import static com.trendswhat.hypebe.studio.service.MediaProcess.validateOutput;

public final class StudioAssembler {
	private StudioAssembler() {}

	static void assemble(StudioFiles files, Studio.Job job, List<Studio.Asset> assets) throws IOException, InterruptedException {
		assemble(files, job.id(), assets, job.audioUpload(), files.video(job.id(), job.renderId()), job.script());
	}

	public static void assemble(StudioFiles files, UUID flow, List<Studio.Asset> assets, String audioUpload, Path output, Studio.Script script)
			throws IOException, InterruptedException {
		var work = Files.createTempDirectory(output.getParent(), "render-");
		try {
			var clips = assets.stream().filter(asset -> asset.segment() != null).toList();
			boolean hasAudio = assets.size() > clips.size() || audioUpload != null;
			if (Files.isRegularFile(output)) {
				try {
					validateOutput(work, output, hasAudio);
					return;
				} catch (IOException ignored) {
					// Keep the old file until a complete replacement has passed validation.
				}
			}
			var command = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y"));
			var titles = script == null ? null
					: TravelVideoTitles.prepare(work, prepareTitleFont(work), script, photo -> files.photo(flow, photo));
			for (var asset : assets) {
				if (!files.hasStoredAsset(flow, asset)) throw new IOException("Generated asset is missing or changed");
				command.addAll(List.of("-threads", "2", "-i", files.generatedAsset(flow, asset).toString()));
			}
			if (audioUpload != null) command.addAll(List.of("-i", files.audio(flow, audioUpload).toString()));
			var filter = new StringBuilder();
			var concatenation = new StringBuilder();
			for (int index = 0; index < clips.size(); index++) {
				var segment = clips.get(index).segment();
				filter.append("[%d:v]fps=24,scale=720:1280:force_original_aspect_ratio=decrease,"
								.formatted(index))
						.append("pad=720:1280:(ow-iw)/2:(oh-ih)/2,setsar=1,")
						.append("tpad=stop_mode=clone:stop_duration=").append(segment.seconds())
						.append(",trim=duration=").append(segment.seconds()).append(",setpts=PTS-STARTPTS");
				filter.append("[v").append(index).append("];");
				concatenation.append("[v").append(index).append("]");
			}
			filter.append(concatenation).append("concat=n=").append(clips.size()).append(":v=1:a=0");
			if (titles != null) filter.append(titles.filters());
			filter.append("[out]");
			if (hasAudio) {
				filter.append(";[").append(clips.size()).append(":a]apad,atrim=duration=").append(Studio.TOTAL_SECONDS).append("[audio]");
			}
			command.addAll(List.of("-filter_complex_threads", "2", "-filter_complex", filter.toString(), "-map", "[out]"));
			if (hasAudio) command.addAll(List.of("-map", "[audio]", "-c:a", "aac"));
			command.addAll(List.of("-c:v", "libx264", "-threads:v", "2", "-preset", "veryfast", "-pix_fmt", "yuv420p",
					"-movflags", "+faststart"));
			if (titles != null) command.addAll(List.of("-metadata", "comment=" + titles.metadata()));
			command.add("video.mp4");
			run(work, command, 180);
			validateOutput(work, work.resolve("video.mp4"), hasAudio);
			Files.move(work.resolve("video.mp4"), output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			clear(work);
		}
	}
}
