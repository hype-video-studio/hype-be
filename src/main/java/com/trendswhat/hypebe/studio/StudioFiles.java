package com.trendswhat.hypebe.studio;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class StudioFiles {
	static final long MAX_ASSET_BYTES = 100_000_000;
	private final RestClient web = StudioHttp.client(Duration.ofSeconds(30))
			.defaultHeader("User-Agent", "HypeStudio/1.0 (contact@trendswhat.com)").build();
	private final Path root = Path.of("build", "studio-media").toAbsolutePath();

	private Path legacyPhoto(UUID flow, int index) {
		return root.resolve(flow.toString()).resolve("photo-" + index + ".jpg");
	}

	private Path cachedPhoto(UUID flow, Studio.Photo photo) {
		var key = Studio.digest(photo.url().getBytes(StandardCharsets.UTF_8));
		return root.resolve(flow.toString()).resolve("reference-" + key + ".jpg");
	}

	Path photo(UUID flow, int index, Studio.Photo photo) {
		var cached = cachedPhoto(flow, photo);
		return Files.isRegularFile(cached) ? cached : legacyPhoto(flow, index);
	}

	String photoFingerprint(UUID flow, int index, Studio.Photo photo) {
		try {
			var path = photo(flow, index, photo);
			return Files.isRegularFile(path) ? Studio.digest(Files.readAllBytes(path)) : null;
		} catch (IOException ex) {
			return null;
		}
	}

	Path video(UUID flow) {
		return root.resolve(flow.toString()).resolve("video.mp4");
	}

	boolean savePhoto(UUID flow, Studio.Photo photo) {
		if (!PlacePhotos.allowedDownload(photo.url())) return false;
		var destination = cachedPhoto(flow, photo);
		if (Files.isRegularFile(destination)) return true;
		try {
			Files.createDirectories(destination.getParent());
			var temporary = Files.createTempFile(destination.getParent(), "source-", ".img");
			try {
				download(photo.url(), temporary, 12_000_000);
				var source = ImageIO.read(temporary.toFile());
				if (source == null || source.getWidth() < 240 || source.getHeight() < 240) return false;
				double scale = Math.min(1.0, 1600.0 / Math.max(source.getWidth(), source.getHeight()));
				var jpg = new BufferedImage((int) (source.getWidth() * scale),
						(int) (source.getHeight() * scale), BufferedImage.TYPE_INT_RGB);
				var graphics = jpg.createGraphics();
				try {
					graphics.drawImage(source, 0, 0, jpg.getWidth(), jpg.getHeight(), Color.BLACK, null);
				} finally {
					graphics.dispose();
				}
				if (!ImageIO.write(jpg, "jpg", temporary.toFile())) return false;
				Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				return true;
			} finally {
				Files.deleteIfExists(temporary);
			}
		} catch (IOException | org.springframework.web.client.RestClientException ex) {
			return false;
		}
	}

	Path audio(UUID flow, String id) {
		return root.resolve(flow.toString()).resolve("audio-" + UUID.fromString(id) + ".mp3");
	}

	String saveAudio(UUID flow, InputStream content) throws IOException, InterruptedException {
		String id = UUID.randomUUID().toString();
		var target = audio(flow, id);
		Files.createDirectories(target.getParent());
		var work = Files.createTempDirectory(target.getParent(), "upload-");
		try {
			var staged = work.resolve("audio.mp3");
			writeBounded(content, staged, 20_000_000);
			run(work, List.of("ffprobe", "-v", "error", "-show_entries", "stream=codec_name,codec_type",
					"-of", "csv=p=0", "audio.mp3"), 10);
			if (Files.readString(work.resolve("process.out")).lines().noneMatch("mp3,audio"::equals)) {
				throw new IOException("An MP3 audio stream is required");
			}
			Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
			return id;
		} finally {
			clear(work);
		}
	}

	void removeAudio(UUID flow, String id) {
		if (id == null) return;
		try {
			Files.deleteIfExists(audio(flow, id));
		} catch (IOException ignored) {
			// The DB is the authority for which upload is attached to this studio.
		}
	}

	void assemble(Studio.Job job, List<Studio.Asset> assets, MediaGenerator video, MusicGenerator music) throws IOException, InterruptedException {
		var output = video(job.id());
		if (Files.isRegularFile(output) && Files.size(output) > 0) return;
		var work = Files.createTempDirectory(output.getParent(), "render-");
		try {
			var command = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y"));
			var clips = assets.stream().filter(asset -> asset.segment() != null).toList();
			for (int index = 0; index < assets.size(); index++) {
				var asset = assets.get(index);
				var name = "asset-" + index;
				if (asset.segment() != null) video.download(asset.url(), work.resolve(name));
				else music.download(asset.url(), work.resolve(name));
				command.addAll(List.of("-threads", "2", "-i", name));
			}
			boolean hasAudio = assets.size() > clips.size() || job.audioUpload() != null;
			if (job.audioUpload() != null) command.addAll(List.of("-i", audio(job.id(), job.audioUpload()).toString()));
			var filter = new StringBuilder();
			var concatenation = new StringBuilder();
			var credits = new java.util.LinkedHashSet<String>();
			for (int index = 0; index < clips.size(); index++) {
				var segment = clips.get(index).segment();
				filter.append("[%d:v]fps=24,scale=720:1280:force_original_aspect_ratio=decrease,"
								.formatted(index))
						.append("pad=720:1280:(ow-iw)/2:(oh-ih)/2,setsar=1,")
						.append("tpad=stop_mode=clone:stop_duration=").append(segment.seconds())
						.append(",trim=duration=").append(segment.seconds()).append(",setpts=PTS-STARTPTS");
				for (var shot : segment.shots()) {
					var photo = job.script().cuts().get(shot.cutIndex()).photo();
					var label = photo.credit() + " / " + photo.license() + " / AI 영상화";
					var creditFile = "credit-" + index + "-" + shot.cutIndex() + ".txt";
					Files.writeString(work.resolve(creditFile), label);
					credits.add(label + " " + photo.sourceUrl() + " " + photo.url());
					filter.append(",drawtext=font='Noto Sans CJK KR':textfile=").append(creditFile)
							.append(":expansion=none:fontcolor=white:fontsize=22:box=1:boxcolor=black@0.72")
							.append(":boxborderw=7:x=20:y=h-th-28:enable='gte(t,").append(shot.startSecond())
							.append(")*lt(t,").append(shot.endSecond()).append(")'");
				}
				filter.append("[v").append(index).append("];");
				concatenation.append("[v").append(index).append("]");
			}
			filter.append(concatenation).append("concat=n=").append(clips.size()).append(":v=1:a=0[out]");
			if (hasAudio) {
				filter.append(";[").append(clips.size()).append(":a]apad,atrim=duration=").append(Studio.TOTAL_SECONDS).append("[audio]");
			}
			command.addAll(List.of("-filter_complex_threads", "2", "-filter_complex", filter.toString(), "-map", "[out]"));
			if (hasAudio) command.addAll(List.of("-map", "[audio]", "-c:a", "aac"));
			command.addAll(List.of("-c:v", "libx264", "-threads:v", "2", "-preset", "veryfast", "-pix_fmt", "yuv420p",
					"-movflags", "+faststart", "-metadata", "comment=" + String.join(" | ", credits), "video.mp4"));
			run(work, command, 180);
			run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
					"stream=duration", "-of", "csv=p=0", "video.mp4"), 10);
			double duration = Double.parseDouble(Files.readString(work.resolve("process.out")).strip());
			double expected = Studio.TOTAL_SECONDS;
			if (!Double.isFinite(duration) || Math.abs(duration - expected) > 0.1) {
				throw new IOException("Unexpected video duration");
			}
			Files.move(work.resolve("video.mp4"), output, StandardCopyOption.ATOMIC_MOVE);

		} finally {
			clear(work);
		}
	}

	private static void clear(Path work) throws IOException {
		try (var paths = Files.list(work)) {
			for (var path : paths.toList()) Files.deleteIfExists(path);
		}
		Files.deleteIfExists(work);
	}

	private static void run(Path work, List<String> command, int timeout) throws IOException, InterruptedException {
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

	private void download(String url, Path path, long limit) throws IOException {
		download(web, URI.create(url), path, limit);
	}

	static void download(RestClient client, URI url, Path path, long limit) throws IOException {
		client.get().uri(url).exchange((request, response) -> {
			if (!response.getStatusCode().is2xxSuccessful()) throw new IOException("Asset download failed");
			if (response.getHeaders().getContentLength() > limit) throw new IOException("Asset size exceeded");
			try (var input = response.getBody()) {
				writeBounded(input, path, limit);
			}
			return null;
		});
	}

	private static void writeBounded(InputStream input, Path path, long limit) throws IOException {
		try (var output = Files.newOutputStream(path)) {
			var buffer = new byte[8192];
			long size = 0;
			for (int count; (count = input.read(buffer)) != -1;) {
				size += count;
				if (size > limit) throw new IOException("Asset size exceeded");
				output.write(buffer, 0, count);
			}
			if (size == 0) throw new IOException("Asset was empty");
		}
	}

}
