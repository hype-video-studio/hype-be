package com.trendswhat.hypebe.studio;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class StudioFiles {
	static final long MAX_ASSET_BYTES = 100_000_000;
	static final long MAX_PHOTO_BYTES = 12_000_000;
	private final RestClient web = StudioHttp.client(Duration.ofSeconds(30))
			.defaultHeader("User-Agent", "HypeStudio/1.0 (contact@trendswhat.com)").build();
	private final Path root = Path.of("build", "studio-media").toAbsolutePath();

	void copyProject(UUID sourceId, UUID id) throws IOException {
		copyProject(sourceId, id, StudioFiles::projectAsset);
	}

	// Only server-resolved UUIDs enter here. Never follow a symlink out of the project's tree.
	void purgeProject(UUID id) throws IOException {
		var directory = root.resolve(id.toString());
		if (Files.notExists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
		Files.walkFileTree(directory, new java.nio.file.SimpleFileVisitor<>() {
			@Override public java.nio.file.FileVisitResult visitFile(Path path, java.nio.file.attribute.BasicFileAttributes attributes) throws IOException {
				Files.delete(path);
				return java.nio.file.FileVisitResult.CONTINUE;
			}

			@Override public java.nio.file.FileVisitResult postVisitDirectory(Path path, IOException error) throws IOException {
				if (error != null) throw error;
				Files.delete(path);
				return java.nio.file.FileVisitResult.CONTINUE;
			}
		});
	}

	Path originalFootage(UUID id) {
		return video(id).resolveSibling(".motion-source.mp4");
	}

	Path originalMaster(UUID id) {
		return video(id).resolveSibling(".motion-source-fhd.mp4");
	}

	// A different preview, including a later version, must never pick up the old master.
	static Path localMaster(Path preview) throws IOException {
		String name = preview.getFileName().toString();
		String version = name.matches("video-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.mp4") ? name.substring(6, 42) + "-" : "";
		return preview.resolveSibling("local-fhd-" + version + fingerprint(preview) + ".mp4");
	}

	void stageRendition(Studio.Job job, UUID id, UUID render) throws IOException {
		copyStoryboard(job, id);
		if (job.status() == Studio.Status.COMPLETE) {
			var original = video(job.id(), render);
			if (!Files.isRegularFile(original, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing original");
			Files.copy(original, originalFootage(id), java.nio.file.LinkOption.NOFOLLOW_LINKS);
			var master = localMaster(original);
			if (Files.isRegularFile(master, java.nio.file.LinkOption.NOFOLLOW_LINKS))
				Files.createLink(originalMaster(id), master);
		}
	}

	Path renditionTimeline(UUID id) {
		return video(id).resolveSibling(".rendition-timeline");
	}

	void linkRendition(UUID flow, UUID id, Path ready, Studio.Script script, String upload, List<Path> linked)
			throws IOException {
		for (var cut : script.cuts()) {
			linkRenditionAsset(cachedPhoto(id, cut.photo()), cachedPhoto(flow, cut.photo()), linked);
		}
		if (upload != null) linkRenditionAsset(audio(id, upload), audio(flow, upload), linked);

		var target = video(flow, id);
		var masterName = localMaster(ready).getFileName();
		var master = video(id).resolveSibling(masterName);
		Files.createLink(target, ready);
		linked.add(target);
		if (Files.isRegularFile(master, java.nio.file.LinkOption.NOFOLLOW_LINKS))
			linkRenditionAsset(master, localMaster(target), linked);
	}

	private static void linkRenditionAsset(Path staged, Path target, List<Path> linked) throws IOException {
		var noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS;
		if (!Files.isRegularFile(staged, noFollow)) throw new IOException("Missing rendition asset");
		if (Files.exists(target, noFollow)) {
			if (!Files.isRegularFile(target, noFollow) || Files.mismatch(staged, target) != -1)
				throw new IOException("Conflicting rendition asset");
			return;
		}
		Files.createLink(target, staged);
		linked.add(target);
	}

	void copyStoryboard(Studio.Job job, UUID id) throws IOException {
		var inputs = new java.util.HashSet<Path>();
		for (var cut : job.script().cuts()) inputs.add(cachedPhoto(job.id(), cut.photo()));
		if (job.audioUpload() != null) inputs.add(audio(job.id(), job.audioUpload()));
		for (var file : inputs) {
			if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new java.nio.file.NoSuchFileException(file.toString());
		}
		var names = inputs.stream().map(file -> file.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
		copyProject(job.id(), id, names::contains);
		for (var file : inputs) {
			if (!Files.isRegularFile(video(id).resolveSibling(file.getFileName()))) throw new java.nio.file.NoSuchFileException(file.toString());
		}
	}

	private void copyProject(UUID sourceId, UUID id, java.util.function.Predicate<String> include) throws IOException {
		var source = root.resolve(sourceId.toString());
		if (!Files.isDirectory(source, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
		var target = Files.createDirectory(root.resolve(id.toString()));
		org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
				new org.springframework.transaction.support.TransactionSynchronization() {
					@Override public void afterCompletion(int status) {
						if (status == STATUS_ROLLED_BACK) {
							try { clear(target); } catch (IOException ignored) { /* No database row exposes this directory. */ }
						}
					}
				});
		try (var paths = Files.list(source)) {
			for (var path : paths.toList()) {
				String name = path.getFileName().toString();
				if (Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) && include.test(name)) {
					Files.copy(path, target.resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS);
				}
			}
		}
	}

	static boolean projectAsset(String name) {
		// Derived renders may be large and may reflect earlier, unsaved variations of this project.
		return !name.startsWith(".") && !name.endsWith(".tmp") && !name.endsWith(".waveform-v1")
				&& !name.startsWith("editor-frame-")
				&& !name.startsWith("editor-picture-") && !name.startsWith("editor-export-")
				&& !name.startsWith("editor-mix-") && !name.startsWith("editor-caption-") && !name.startsWith("editor-scenes-");
	}

	private Path cachedPhoto(UUID flow, Studio.Photo photo) {
		return referenceFile(flow, photoKey(photo));
	}

	static String photoKey(Studio.Photo photo) {
		return Studio.digest(photo.url().getBytes(StandardCharsets.UTF_8));
	}

	Path referenceFile(UUID flow, String key) {
		return root.resolve(flow.toString()).resolve("reference-" + key + ".jpg");
	}

	Path referenceSigningKey() {
		return root.resolve(".reference-signing-key");
	}

	Path photo(UUID flow, int index, Studio.Photo photo) {
		return cachedPhoto(flow, photo);
	}

	String photoFingerprint(UUID flow, int index, Studio.Photo photo) {
		try {
			var path = photo(flow, index, photo);
			return Files.isRegularFile(path) ? fingerprint(path) : null;
		} catch (IOException ex) {
			return null;
		}
	}

	Path photoChoices(UUID flow, String revision, int index) {
		return root.resolve(flow.toString()).resolve("choices-" + revision + "-" + index + ".json");
	}

	Path video(UUID flow) {
		return root.resolve(flow.toString()).resolve("video.mp4");
	}

	Path video(UUID flow, UUID render) {
		return render == null ? video(flow) : root.resolve(flow.toString()).resolve("video-" + render + ".mp4");
	}

	Path clipThumbnail(UUID flow, Studio.Asset asset) throws IOException, InterruptedException {
		var source = generatedAsset(flow, asset);
		var version = Studio.digest(asset.contentHash().getBytes(StandardCharsets.UTF_8));
		var output = source.resolveSibling(source.getFileName() + "-" + version + ".jpg");
		if (Files.isRegularFile(output)) return output;
		if (!hasStoredAsset(flow, asset)) throw new IOException("Clip source is unavailable");
		var work = Files.createTempDirectory(source.getParent(), "thumbnail-");
		try {
			var frame = "frame.jpg";
			run(work, List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin",
					"-ss", Double.toString(asset.segment().seconds() / 2.0), "-threads", "1", "-i", source.toString(),
					"-frames:v", "1", "-vf", "scale=320:-2", "-threads", "1", frame), 15);
			Files.move(work.resolve(frame), output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return output;
		} finally {
			clear(work);
		}
	}

	boolean savePhoto(UUID flow, Studio.Photo photo) {
		var destination = cachedPhoto(flow, photo);
		if (photo.origin() != null) return Files.isRegularFile(destination);
		if (!PlacePhotos.allowedDownload(photo.url())) return false;
		if (Files.isRegularFile(destination)) return true;
		try {
			Files.createDirectories(destination.getParent());
			var temporary = Files.createTempFile(destination.getParent(), "source-", ".img");
			try {
				download(photo.url(), temporary, MAX_PHOTO_BYTES);
				var source = readLocalPhoto(temporary);
				if (!ImageIO.write(fitReference(source, 1600), "jpg", temporary.toFile())) return false;
				if (photo.contentHash() != null && !photo.contentHash().equals(fingerprint(temporary))) return false;
				Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				return true;
			} finally {
				Files.deleteIfExists(temporary);
			}
		} catch (IOException | org.springframework.web.client.RestClientException ex) {
			return false;
		}
	}

	Studio.Photo generatedPhoto(UUID flow, String key) {
		var photo = Studio.Photo.local(Studio.PhotoOrigin.AI, key, null);
		var hash = photoFingerprint(flow, 0, photo);
		return hash == null ? null : photo.withHash(hash);
	}

	Studio.Photo saveLocalPhoto(UUID flow, InputStream input, Studio.PhotoOrigin origin, String inputKey) throws IOException {
		var folder = root.resolve(flow.toString());
		Files.createDirectories(folder);
		var work = Files.createTempDirectory(folder, "reference-upload-");
		try {
			var staged = work.resolve("original");
			writeBounded(input, staged, MAX_PHOTO_BYTES);
			var image = readLocalPhoto(staged);
			var jpeg = work.resolve("reference.jpg");
			Files.write(jpeg, referenceJpeg(fitReference(image, 2560)));
			var hash = fingerprint(jpeg);
			var photo = Studio.Photo.local(origin, inputKey == null ? hash : inputKey, hash);
			Files.move(jpeg, cachedPhoto(flow, photo), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return photo;
		} finally {
			clear(work);
		}
	}

	byte[] storyboardPhoto(UUID flow, Studio.Photo photo) throws IOException {
		var jpg = fitReference(readLocalPhoto(cachedPhoto(flow, photo), 1), 512);
		try (var bytes = new ByteArrayOutputStream()) {
			if (!ImageIO.write(jpg, "jpg", bytes)) throw new IOException("JPEG encoder is unavailable");
			return bytes.toByteArray();
		}
	}

	// Project references may later be cropped for an FHD camera pass. Limit their
	// dimensions and strip embedded metadata without the thumbnail JPEG preset.
	static byte[] referenceJpeg(BufferedImage image) throws IOException {
		var writers = ImageIO.getImageWritersByFormatName("jpeg");
		if (!writers.hasNext()) throw new IOException("JPEG encoder unavailable");
		var writer = writers.next();
		var buffer = new ByteArrayOutputStream();
		try (var output = new MemoryCacheImageOutputStream(buffer)) {
			var options = writer.getDefaultWriteParam();
			options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			options.setCompressionQuality(0.95f);
			writer.setOutput(output);
			writer.write(null, new IIOImage(image, null, null), options);
		} finally {
			writer.dispose();
		}
		if (buffer.size() > MAX_PHOTO_BYTES) throw new IOException("Reference too large");
		return buffer.toByteArray();
	}

	private static BufferedImage fitReference(BufferedImage source, int longestSide) {
		double scale = Math.min(1.0, (double) longestSide / Math.max(source.getWidth(), source.getHeight()));
		var rgb = new BufferedImage(Math.max(1, (int) (source.getWidth() * scale)),
				Math.max(1, (int) (source.getHeight() * scale)), BufferedImage.TYPE_INT_RGB);
		var graphics = rgb.createGraphics();
		try {
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			graphics.drawImage(source, 0, 0, rgb.getWidth(), rgb.getHeight(), Color.BLACK, null);
		} finally {
			graphics.dispose();
		}
		return rgb;
	}

	String videoFirstFrame(UUID flow, Studio.Photo photo) throws IOException {
		var cached = cachedPhoto(flow, photo);
		if (!Files.isRegularFile(cached) && !savePhoto(flow, photo)) throw new IOException("Reference photo unavailable");
		return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(portraitJpeg(cached));
	}

	static BufferedImage portrait(Path cached) throws IOException {
		return portrait(cached, 720, 1280);
	}

	// The optional camera pass uses a lossless reference, separate from the small model input.
	static byte[] portraitReference(Path cached) {
		try (var image = new ByteArrayOutputStream()) {
			if (ImageIO.write(portrait(cached, 1080, 1920), "png", image) && image.size() <= 8_000_000)
				return image.toByteArray();
		} catch (IOException ignored) { /* Retain the generated video if the reference is no longer readable. */ }
		return null;
	}

	private static BufferedImage portrait(Path cached, int width, int height) throws IOException {
		var source = readLocalPhoto(cached, 1);
		int cropWidth = (int) Math.max(1, Math.min(source.getWidth(), (long) source.getHeight() * width / height));
		int cropHeight = (int) Math.max(1, Math.min(source.getHeight(), (long) source.getWidth() * height / width));
		int x = (source.getWidth() - cropWidth) / 2;
		int y = (source.getHeight() - cropHeight) / 2;
		var portrait = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		var graphics = portrait.createGraphics();
		try {
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			graphics.drawImage(source, 0, 0, width, height, x, y, x + cropWidth, y + cropHeight, null);
		} finally {
			graphics.dispose();
		}
		return portrait;
	}

	// A 720 × 1280 RGB PNG fits in the worker's 4 MB JSON line even after Base64.
	static byte[] motionInput(Path cached) throws IOException {
		try (var image = new ByteArrayOutputStream()) {
			if (!ImageIO.write(portrait(cached), "png", image) || image.size() > 2_900_000)
				throw new IOException("Could not prepare motion reference");
			return image.toByteArray();
		}
	}

	static byte[] portraitJpeg(Path cached) throws IOException {
		try (var image = new ByteArrayOutputStream()) {
			if (!ImageIO.write(portrait(cached), "jpeg", image)) throw new IOException("JPEG encoder unavailable");
			return image.toByteArray();
		}
	}

	private static BufferedImage readLocalPhoto(Path source) throws IOException {
		return readLocalPhoto(source, 240);
	}

	private static BufferedImage readLocalPhoto(Path source, int minimumSide) throws IOException {
		try (var input = ImageIO.createImageInputStream(source.toFile())) {
			if (input == null) throw new IOException("Unsupported image");
			var readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) throw new IOException("Unsupported image");
			var reader = readers.next();
			try {
				if (!List.of("JPEG", "PNG").contains(reader.getFormatName().toUpperCase(Locale.ROOT))) {
					throw new IOException("Only JPEG and PNG images are supported");
				}
				reader.setInput(input, true, true);
				int width = reader.getWidth(0);
				int height = reader.getHeight(0);
				if (width < minimumSide || height < minimumSide || (long) width * height > 24_000_000) {
					throw new IOException("Unsupported image dimensions");
				}
				return reader.read(0);
			} finally {
				reader.dispose();
			}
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

	Path editorAudio(UUID flow, UUID id) {
		return root.resolve(flow.toString()).resolve("editor-audio-" + id + ".wav");
	}

	StudioAudio.Media saveEditorAudio(UUID flow, String name, InputStream content) throws IOException, InterruptedException {
		var id = UUID.randomUUID();
		var target = editorAudio(flow, id);
		Files.createDirectories(target.getParent());
		var work = Files.createTempDirectory(target.getParent(), "audio-media-");
		try {
			writeBounded(content, work.resolve("source"), StudioAudio.MAX_UPLOAD_BYTES);
			run(work, List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe", "-show_entries",
					"format=format_name,duration", "-of", "default=noprint_wrappers=1", "source"), 10);
			var fields = Files.readAllLines(work.resolve("process.out"));
			var format = fields.stream().filter(field -> field.startsWith("format_name=")).findFirst().orElse("");
			if (!format.equals("format_name=mp3") && !format.equals("format_name=wav")) {
				throw new IOException("Expected MP3 or WAV audio");
			}
			try {
				double seconds = Double.parseDouble(fields.stream().filter(field -> field.startsWith("duration="))
						.findFirst().orElse("duration=0").substring("duration=".length()));
				if (!Double.isFinite(seconds) || seconds <= 0 || seconds > StudioAudio.MAX_DURATION_SECONDS) {
					throw new IOException("Audio duration is outside the supported range");
				}
			} catch (NumberFormatException ex) {
				throw new IOException("Audio duration could not be read", ex);
			}
			run(work, List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-protocol_whitelist", "file,pipe",
					"-threads", "1", "-i", "source", "-map", "0:a:0", "-vn", "-t", Integer.toString(StudioAudio.MAX_DURATION_SECONDS),
					"-map_metadata", "-1", "-c:a", "pcm_s16le", "-ac", "2", "-ar", Integer.toString(StudioAudio.SAMPLE_RATE),
					"normalized.wav"), 35);
			run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=duration_ts",
					"-of", "default=noprint_wrappers=1:nokey=1", "normalized.wav"), 10);
			int duration;
			try {
				duration = Integer.parseInt(Files.readString(work.resolve("process.out")).strip()) / StudioAudio.SAMPLES_PER_FRAME;
			} catch (NumberFormatException ex) {
				throw new IOException("Decoded audio duration could not be read", ex);
			}
			if (duration < 1) throw new IOException("Audio is shorter than one frame");
			Files.move(work.resolve("normalized.wav"), target, StandardCopyOption.ATOMIC_MOVE);
			return new StudioAudio.Media(id, name, duration);
		} finally {
			clear(work);
		}
	}

	List<Integer> audioWaveform(UUID flow, StudioAudio.Media media) throws IOException {
		var source = editorAudio(flow, media.id());
		var cached = source.resolveSibling(source.getFileName() + ".waveform-v1");
		if (Files.isRegularFile(cached)) {
			return Files.readAllLines(cached).stream().map(Integer::parseInt).toList();
		}
		int buckets = Math.min(192, media.durationFrames());
		var peaks = new int[buckets];
		try (var sound = javax.sound.sampled.AudioSystem.getAudioInputStream(source.toFile())) {
			var format = sound.getFormat();
			int frameSize = format.getFrameSize();
			long frames = sound.getFrameLength();
			if (frames <= 0 || frameSize < 2 || frameSize > 4 || format.isBigEndian()
					|| format.getSampleSizeInBits() != 16 || frameSize != format.getChannels() * 2) {
				throw new IOException("Unexpected normalized audio format");
			}
			var buffer = new byte[4096 * frameSize];
			long offset = 0;
			for (int read; offset < frames && (read = sound.read(buffer)) != -1;) {
				for (int position = 0; position + frameSize <= read && offset < frames; position += frameSize, offset++) {
					int bucket = (int) (offset * buckets / frames);
					for (int channel = 0; channel < frameSize; channel += 2) {
						int sample = (short) ((buffer[position + channel] & 0xff) | buffer[position + channel + 1] << 8);
						peaks[bucket] = Math.max(peaks[bucket], Math.abs(sample));
					}
				}
			}
		} catch (javax.sound.sampled.UnsupportedAudioFileException invalid) {
			throw new IOException("Normalized audio is unreadable", invalid);
		}
		var waveform = java.util.Arrays.stream(peaks).map(peak -> peak * 100 / 32768).boxed().toList();
		var staged = Files.createTempFile(cached.getParent(), "waveform-", ".tmp");
		try {
			Files.write(staged, waveform.stream().map(String::valueOf).toList());
			Files.move(staged, cached, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(staged);
		}
		return waveform;
	}

	Path editorExport(UUID flow, String id) {
		return root.resolve(flow.toString()).resolve("editor-mix-" + id + ".mp4");
	}

	private static String sourceStamp(Path source) throws IOException {
		return Studio.digest((source.getFileName() + ":" + Files.size(source) + ":" + Files.getLastModifiedTime(source))
				.getBytes(StandardCharsets.UTF_8));
	}

	Path editorCaptionFile(UUID flow, String id) {
		return root.resolve(flow.toString()).resolve("editor-caption-" + id + ".vtt");
	}

	String bindEditorCaptions(UUID flow, String mixId, List<StudioTimeline.Caption> cues, boolean burn)
			throws IOException, InterruptedException {
		var captions = StudioTimeline.captions(cues);
		var format = burn ? "export-subtitles-v1" : "export-sidecar-v1";
		var id = Studio.digest((format + "\n" + mixId + "\n" + captions).getBytes(StandardCharsets.UTF_8));
		var caption = editorCaptionFile(flow, id);
		var video = editorExport(flow, id);
		if (Files.isRegularFile(caption) && Files.isRegularFile(video)) return id;
		var work = Files.createTempDirectory(video.getParent(), "final-subtitles-");
		try {
			if (!Files.isRegularFile(caption)) {
				var staged = Files.writeString(work.resolve("captions.vtt"), captions);
				Files.move(staged, caption, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			if (!Files.isRegularFile(video)) {
				var source = editorExport(flow, mixId);
				if (burn) {
					var filters = TravelVideoTitles.subtitles(work, prepareTitleFont(work), cues);
					renderText(work, source, video, filters, null);
				} else {
					linkExport(video, source);
				}
			}
		} finally {
			clear(work);
		}
		return id;
	}

	private static void renderText(Path work, Path input, Path output, String filters, String metadata)
			throws IOException, InterruptedException {
		var staged = work.resolve("formatted.mp4");
		var command = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i",
				input.toString(), "-filter_threads", "1", "-vf", "setpts=N/(24*TB)," + filters, "-map", "0:v:0",
				"-map", "0:a:0?", "-map_metadata", "0", "-c:a", "copy", "-c:v", "libx264", "-threads:v", "2",
				"-preset", "veryfast", "-bf", "0", "-pix_fmt", "yuv420p", "-video_track_timescale", "12288", "-movflags", "+faststart"));
		if (metadata != null) command.addAll(List.of("-metadata", "comment=" + metadata));
		command.add(staged.toString());
		run(work, command, 100);
		validatePicture(work, staged);
		validateEditorClock(work, staged);
		Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}

	Path editorFrame(Path source, int frame) throws IOException {
		return source.resolveSibling("editor-frame-" + sourceStamp(source) + "-" + frame + ".jpg");
	}

	List<Integer> editorSceneChanges(Path source) throws IOException, InterruptedException {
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
				.map(time -> (int) Math.round(time * StudioAudio.FRAMES_PER_SECOND))
				.filter(frame -> frame > 0 && frame < StudioAudio.TOTAL_FRAMES).distinct().sorted().toList();
	}

	void extractEditorFrame(Path source, int frame, Path output) throws IOException, InterruptedException {
		if (Files.isRegularFile(output)) return;
		var work = Files.createTempDirectory(output.getParent(), "editor-frame-");
		try {
			int second = frame / StudioAudio.FRAMES_PER_SECOND;
			int offset = frame % StudioAudio.FRAMES_PER_SECOND;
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

	Path editorPicture(UUID flow, String id) {
		return root.resolve(flow.toString()).resolve("editor-picture-" + id + ".mp4");
	}

	Path editorVisual(UUID flow, StudioVisual.Asset asset) {
		return root.resolve(flow.toString()).resolve("editor-visual-" + asset.id()
				+ (asset.kind() == StudioVisual.Kind.PHOTO ? ".png" : ".mp4"));
	}

	Path editorVisualThumbnail(UUID flow, StudioVisual.Asset asset) {
		var source = editorVisual(flow, asset);
		return asset.kind() == StudioVisual.Kind.PHOTO ? source : source.resolveSibling(source.getFileName() + ".jpg");
	}

	StudioVisual.Asset saveEditorVisual(UUID flow, String name, StudioVisual.Kind kind, InputStream content)
			throws IOException, InterruptedException {
		return prepareVisual(flow, name, kind, content, null).asset();
	}

	// Keep storage dimensions out of the public timeline schema. A mixed project
	// needs a full-size master if even one of the source files has that detail.
	record PreparedVisual(StudioVisual.Asset asset, EditorResolution grid) {}

	PreparedVisual prepareVisual(UUID flow, String name, StudioVisual.Kind kind, InputStream content, Path sound)
			throws IOException, InterruptedException {
		var folder = root.resolve(flow.toString());
		Files.createDirectories(folder);
		var id = UUID.randomUUID();
		var work = Files.createTempDirectory(folder, "visual-media-");
		try {
			var source = work.resolve("source");
			writeBounded(content, source, kind == StudioVisual.Kind.PHOTO ? MAX_PHOTO_BYTES : StudioVisual.MAX_VIDEO_BYTES);
			if (kind == StudioVisual.Kind.PHOTO) {
				var image = readLocalPhoto(source, 1);
				var grid = EditorResolution.forInput(image.getWidth(), image.getHeight());
				double scale = Math.min(1.0, (double) grid.height / Math.max(image.getWidth(), image.getHeight()));
				var resized = new BufferedImage(Math.max(1, (int) (image.getWidth() * scale)),
						Math.max(1, (int) (image.getHeight() * scale)), BufferedImage.TYPE_INT_ARGB);
				var graphics = resized.createGraphics();
				try {
					graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
					graphics.drawImage(image, 0, 0, resized.getWidth(), resized.getHeight(), null);
				} finally {
					graphics.dispose();
				}
				var staged = work.resolve("visual.png");
				if (!ImageIO.write(resized, "png", staged.toFile())) throw new IOException("PNG encoder unavailable");
				var asset = new StudioVisual.Asset(id, name, kind, StudioAudio.TOTAL_FRAMES);
				Files.move(staged, editorVisual(flow, asset), StandardCopyOption.ATOMIC_MOVE);
				return new PreparedVisual(asset, grid);
			}
			run(work, List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe", "-f", "mov", "-select_streams", "v:0",
					"-show_entries", "stream=width,height", "-of", "default=nw=1:nk=1", "source"), 10);
			var dimensions = Files.readString(work.resolve("process.out")).strip().lines().toArray(String[]::new);
			if (dimensions.length != 2 || Long.parseLong(dimensions[0]) * Long.parseLong(dimensions[1]) > 8_294_400
					|| Integer.parseInt(dimensions[0]) < 2 || Integer.parseInt(dimensions[1]) < 2) {
				throw new IOException("Unsupported MP4 dimensions");
			}
			var grid = EditorResolution.forInput(Integer.parseInt(dimensions[0]), Integer.parseInt(dimensions[1]));
			var staged = work.resolve("visual.mp4");
			run(work, List.of("ffmpeg", "-v", "error", "-nostdin", "-protocol_whitelist", "file,pipe", "-threads", "1",
					"-f", "mov", "-i", "source", "-map", "0:v:0", "-an", "-filter_threads", "1",
					"-vf", "fps=24," + containedScale(grid.width, grid.height, ":flags=lanczos+accurate_rnd" + LocalMovie.SDR),
					"-frames:v", Integer.toString(StudioAudio.TOTAL_FRAMES), "-metadata:s:v", "rotate=0", "-map_metadata", "-1",
					"-c:v", "libx264", "-threads:v", "2", "-preset", "veryfast", "-pix_fmt", "yuv420p",
					"-crf", grid == EditorResolution.FHD ? "15" : "18", "-maxrate", "14M", "-bufsize", "28M",
					"-colorspace", "bt709", "-color_trc", "bt709", "-color_primaries", "bt709", "-color_range", "tv",
					staged.toString()), grid == EditorResolution.FHD ? 100 : 65);
			run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=nb_frames",
					"-of", "default=nw=1:nk=1", staged.toString()), 10);
			int frames = Integer.parseInt(Files.readString(work.resolve("process.out")).strip());
			if (frames < 1 || frames > StudioAudio.TOTAL_FRAMES) throw new IOException("Unsupported MP4 duration");
			if (sound != null) sourceSound(work, sound, frames);
			var asset = new StudioVisual.Asset(id, name, kind, frames);
			run(work, List.of("ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i", staged.toString(),
					"-frames:v", "1", "-vf", containedScale(240, 426), "-threads", "1", "poster.jpg"), 15);
			Files.move(staged, editorVisual(flow, asset), StandardCopyOption.ATOMIC_MOVE);
			try {
				Files.move(work.resolve("poster.jpg"), editorVisualThumbnail(flow, asset), StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException error) {
				Files.deleteIfExists(editorVisual(flow, asset));
				throw error;
			}
			return new PreparedVisual(asset, grid);
		} catch (NumberFormatException error) {
			throw new IOException("Visual media format is unsupported", error);
		} finally {
			clear(work);
		}
	}

	private static void sourceSound(Path work, Path sound, int frames) throws IOException, InterruptedException {
		run(work, List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe", "-f", "mov",
				"-select_streams", "a:0", "-show_entries", "stream=index", "-of", "csv=p=0", "source"), 10);
		if (Files.readString(work.resolve("process.out")).isBlank()) return;
		// Pad before looping. A shorter audio stream should not drift with every repetition of a short shot.
		int samples = frames * StudioAudio.SAMPLES_PER_FRAME;
		run(work, List.of("ffmpeg", "-v", "error", "-nostdin", "-protocol_whitelist", "file,pipe", "-threads", "1",
				"-f", "mov", "-t", "30", "-i", "source", "-map", "0:a:0", "-vn", "-filter_threads", "1",
				"-af", "aresample=48000:async=1:first_pts=0,apad=whole_len=" + samples + ",atrim=end_sample=" + samples,
				"-map_metadata", "-1", "-ac", "2", "-ar", "48000", "-c:a", "pcm_s16le", sound.toString()), 30);
		if (Files.size(sound) < samples * 4L) throw new IOException("Incomplete original sound");
	}

	static String containedScale(int width, int height) {
		return containedScale(width, height, "");
	}

	private static String containedScale(int width, int height, String options) {
		String factor = "min(" + width + "/iw," + height + "/ih)";
		return "scale=w='max(2,trunc(iw*" + factor + "/2)*2)':h='max(2,trunc(ih*" + factor + "/2)*2)'" + options + ",setsar=1";
	}

	Path renderEditorPicture(UUID flow, Studio.Version version, StudioTimeline.Arrangement edit, Map<UUID, StudioVisual.Asset> assets)
			throws IOException, InterruptedException {
		return renderEditorPicture(flow, version, edit, assets, List.of());
	}

	Path renderEditorPicture(UUID flow, Studio.Version version, StudioTimeline.Arrangement edit, Map<UUID, StudioVisual.Asset> assets,
			List<StudioTimeline.Caption> burn) throws IOException, InterruptedException {
		return renderEditorPicture(flow, version, edit, assets, burn, EditorResolution.HD);
	}

	Path renderEditorPicture(UUID flow, Studio.Version version, StudioTimeline.Arrangement edit, Map<UUID, StudioVisual.Asset> assets,
			List<StudioTimeline.Caption> burn, EditorResolution resolution) throws IOException, InterruptedException {
		var original = video(flow, version.legacy() ? null : version.id());
		boolean hd = resolution == EditorResolution.HD;
		if (hd && !StudioTimeline.needsRender(edit) && burn.isEmpty()) return original;
		var master = hd ? null : localMaster(original);
		boolean full = master != null && Files.isRegularFile(master, java.nio.file.LinkOption.NOFOLLOW_LINKS);
		if (full && !StudioTimeline.needsRender(edit) && burn.isEmpty()) return master;
		var clean = full ? null : cleanEditorSource(flow, version, original);
		var source = full ? master : clean == null ? original : clean;
		var input = full ? EditorResolution.FHD : EditorResolution.HD;
		var ranges = StudioTimeline.needsRender(edit.clips()) ? StudioPictureGraph.ranges(edit.clips()) : List.<StudioPictureGraph.Range>of();
		boolean reorderSound = version.script().hasSourceSound() && !StudioTimeline.isSourceOrder(edit.clips());
		var spans = clean == null ? List.<StudioTimeline.SourceSpan>of()
				: StudioTimeline.sourceSpans(edit.clips(), StudioTimeline.sourceCuts(version));
		var format = hd ? "composite-v2" : full ? "master-fhd-v1" : "composite-fhd-v1";
		var id = Studio.digest((format + "\n" + fingerprint(source) + "\n" + ranges + "\n" + reorderSound
				+ "\n" + edit.visuals() + "\n" + (clean == null ? "" : version.script()) + "\n" + spans
				+ "\n" + StudioTimeline.captions(burn)).getBytes(StandardCharsets.UTF_8));
		var output = editorPicture(flow, id);
		if (Files.isRegularFile(output)) return output;
		if (ranges.size() > StudioPictureGraph.MAX_INPUT_RANGES) {
			// Batching bounds memory on a heavily split timeline.
			source = renderManyRanges(flow, source, edit.clips(), ranges, reorderSound, input);
			if (input == resolution && clean == null && edit.visuals().isEmpty() && burn.isEmpty()) return source;
			ranges = List.of();
			reorderSound = false;
		}
		var work = Files.createTempDirectory(output.getParent(), "visual-composite-");
		try {
			var font = clean != null || !burn.isEmpty() ? prepareTitleFont(work) : null;
			var titles = clean == null ? null
					: TravelVideoTitles.prepare(work, font, version.script(), spans, photo -> cachedPhoto(flow, photo), resolution);
			var text = titles == null ? "" : titles.filters().substring(1);
			if (!burn.isEmpty()) text += (text.isEmpty() ? "" : ",") + TravelVideoTitles.subtitles(work, font, burn, resolution);
			var args = StudioPictureGraph.command(source, ranges, reorderSound ? edit.clips() : List.of(),
					edit.visuals(), assets, asset -> editorVisual(flow, asset), text, titles == null ? null : titles.metadata(), resolution, input);
			run(work, args, hd ? 115 : 170);
			var staged = work.resolve("composite.mp4");
			validatePicture(work, staged, resolution);
			validateEditorClock(work, staged);
			Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return output;
		} finally {
			clear(work);
		}
	}

	private Path cleanEditorSource(UUID flow, Studio.Version version, Path original) throws IOException, InterruptedException {
		var id = Studio.digest(("editor-clean-v1\n" + fingerprint(original)).getBytes(StandardCharsets.UTF_8));
		var output = editorPicture(flow, id);
		if (Files.isRegularFile(output)) return output;
		var assets = version.assets();
		int seconds = assets.stream().map(Studio.Asset::segment).filter(java.util.Objects::nonNull)
				.mapToInt(Studio.Segment::seconds).sum();
		if (seconds != Studio.TOTAL_SECONDS || assets.stream().anyMatch(asset -> !Files.isRegularFile(generatedAsset(flow, asset)))
				|| (version.audioUpload() != null && !Files.isRegularFile(audio(flow, version.audioUpload())))) return null;
		assemble(flow, assets, version.audioUpload(), output, null);
		return output;
	}

	private Path renderManyRanges(UUID flow, Path source, List<StudioTimeline.Clip> clips, List<StudioPictureGraph.Range> ranges,
			boolean sourceSound, EditorResolution input) throws IOException, InterruptedException {
		var kind = sourceSound ? "batch-location-v1" : "batch-v1";
		if (input == EditorResolution.FHD) kind += "-master";
		var id = Studio.digest((kind + "\n" + fingerprint(source) + "\n" + ranges).getBytes(StandardCharsets.UTF_8));
		var output = editorPicture(flow, id);
		if (Files.isRegularFile(output)) return output;
		var work = Files.createTempDirectory(output.getParent(), "picture-edit-");
		try {
			var list = new StringBuilder();
			int index = 0;
			for (int offset = 0; offset < ranges.size(); offset += StudioPictureGraph.MAX_INPUT_RANGES) {
				var batch = ranges.subList(offset, Math.min(offset + StudioPictureGraph.MAX_INPUT_RANGES, ranges.size()));
				var part = "part-" + index++ + ".mp4";
				run(work, StudioPictureGraph.partial(source, batch, part, input), input == EditorResolution.HD ? 60 : 120);
				list.append("file '").append(part).append("'\n")
						.append("duration ").append(StudioPictureGraph.duration(batch) / (double) StudioAudio.FRAMES_PER_SECOND).append('\n');
			}
			Files.writeString(work.resolve("parts.txt"), list);
			var staged = work.resolve("edited.mp4");
			var join = new ArrayList<>(List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-f", "concat",
					"-safe", "1", "-i", "parts.txt", "-i", source.toString(), "-map", "0:v:0", "-c:v", "copy"));
			if (sourceSound) {
				join.addAll(List.of("-filter_complex_threads", "1", "-filter_complex", StudioLocationSound.filter(clips),
						"-map", "[sound]", "-c:a", "aac", "-threads:a", "1", "-b:a", "160k"));
			} else {
				join.addAll(List.of("-map", "1:a:0?", "-c:a", "copy"));
			}
			join.addAll(List.of("-map_metadata", "1", "-video_track_timescale", "12288", "-movflags", "+faststart", staged.toString()));
			run(work, join, 30);
			validatePicture(work, staged, input);
			validateEditorClock(work, staged);
			Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return output;
		} finally {
			clear(work);
		}
	}

	static void validateEditorClock(Path work, Path video) throws IOException, InterruptedException {
		run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
				"packet=pts,dts,duration", "-of", "csv=p=0", video.toString()), 12);
		var packets = Files.readAllLines(work.resolve("process.out"));
		if (packets.size() != StudioAudio.TOTAL_FRAMES) throw new IOException("Editor frame count changed");
		int ticksPerFrame = 12_288 / StudioAudio.FRAMES_PER_SECOND;
		for (int frame = 0; frame < packets.size(); frame++) {
			int time = frame * ticksPerFrame;
			if (!packets.get(frame).equals(time + "," + time + "," + ticksPerFrame)) {
				throw new IOException("Editor frame timestamps changed");
			}
		}
	}

	private static void linkExport(Path target, Path source) throws IOException {
		try {
			Files.createLink(target, source);
		} catch (java.nio.file.FileAlreadyExistsException ex) {
			if (!Files.isRegularFile(target)) throw ex;
		}
	}

	String mixEditorAudio(UUID flow, Path picture, StudioAudio.Arrangement edit) throws IOException, InterruptedException {
		return mixEditorAudio(flow, picture, edit, EditorResolution.HD);
	}

	String mixEditorAudio(UUID flow, Path picture, StudioAudio.Arrangement edit, EditorResolution resolution)
			throws IOException, InterruptedException {
		var id = Studio.digest((fingerprint(picture) + "\n" + edit).getBytes(StandardCharsets.UTF_8));
		var output = editorExport(flow, id);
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
				ffmpeg.addAll(List.of("-threads", "1", "-i", editorAudio(flow, clip.mediaId()).toString()));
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
					+ StudioAudio.TOTAL_FRAMES * StudioAudio.SAMPLES_PER_FRAME + "[mix]");
			ffmpeg.addAll(List.of("-filter_complex_threads", "1", "-filter_complex", String.join(";", filters),
					"-map", "0:v:0", "-map", "[mix]", "-map_metadata", "0", "-c:v", "copy", "-threads:a", "1",
					"-c:a", "aac", "-movflags", "+faststart", "mixed.mp4"));
			run(work, ffmpeg, 60);
			var staged = work.resolve("mixed.mp4");
			validateOutput(work, staged, true, resolution);
			Files.move(staged, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return id;
		} finally {
			clear(work);
		}
	}

	private Path generatedAsset(UUID flow, Studio.Asset asset) {
		var key = Studio.digest((asset.provider() + "\n" + asset.remoteId()).getBytes(StandardCharsets.UTF_8));
		return root.resolve(flow.toString()).resolve("generated-" + key);
	}

	boolean hasStoredAsset(UUID flow, Studio.Asset asset) throws IOException {
		return asset.contentHash() != null && asset.contentHash().equals(storedHash(flow, asset));
	}

	String storedHash(UUID flow, Studio.Asset asset) throws IOException {
		if (asset.remoteId() == null) return null;
		var cached = generatedAsset(flow, asset);
		return Files.isRegularFile(cached) ? fingerprint(cached) : null;
	}

	String storeAsset(UUID flow, Studio.Asset asset, String locator, GenerationProvider adapter)
			throws IOException, InterruptedException {
		var target = generatedAsset(flow, asset);
		Files.createDirectories(target.getParent());
		var work = Files.createTempDirectory(target.getParent(), "asset-");
		try {
			var payload = work.resolve("media");
			adapter.download(locator, payload);
			String stream = asset.segment() == null ? "audio" : "video";
			run(work, List.of("ffprobe", "-v", "error", "-show_entries", "stream=codec_type",
					"-of", "csv=p=0", "media"), 15);
			if (Files.readString(work.resolve("process.out")).lines().noneMatch(stream::equals)) {
				throw new IOException("Missing generated " + stream + " stream");
			}
			var hash = fingerprint(payload);
			Files.move(payload, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			return hash;
		} finally {
			clear(work);
		}
	}

	private static String fingerprint(Path path) throws IOException {
		try (var input = new DigestInputStream(Files.newInputStream(path),
				java.security.MessageDigest.getInstance("SHA-256"))) {
			input.transferTo(OutputStream.nullOutputStream());
			return java.util.HexFormat.of().formatHex(input.getMessageDigest().digest());
		} catch (java.security.NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	void assemble(Studio.Job job, List<Studio.Asset> assets) throws IOException, InterruptedException {
		assemble(job.id(), assets, job.audioUpload(), video(job.id(), job.renderId()), job.script());
	}

	private void assemble(UUID flow, List<Studio.Asset> assets, String audioUpload, Path output, Studio.Script script)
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
					: TravelVideoTitles.prepare(work, prepareTitleFont(work), script, photo -> cachedPhoto(flow, photo));
			for (int index = 0; index < assets.size(); index++) {
				var asset = assets.get(index);
				if (!hasStoredAsset(flow, asset)) throw new IOException("Generated asset is missing or changed");
				command.addAll(List.of("-threads", "2", "-i", generatedAsset(flow, asset).toString()));
			}
			if (audioUpload != null) command.addAll(List.of("-i", audio(flow, audioUpload).toString()));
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

	private static void validateOutput(Path work, Path video, boolean hasAudio) throws IOException, InterruptedException {
		validateOutput(work, video, hasAudio, EditorResolution.HD);
	}

	private static void validateOutput(Path work, Path video, boolean hasAudio, EditorResolution resolution)
			throws IOException, InterruptedException {
		validatePicture(work, video, resolution);
		run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a", "-show_entries",
				"stream=codec_name,duration", "-of", "default=noprint_wrappers=1", video.toString()), 12);
		var audio = Files.readAllLines(work.resolve("process.out"));
		if (hasAudio ? !audio.contains("codec_name=aac") || !durationMatches(audio) : !audio.isEmpty()) {
			throw new IOException("Unexpected video audio stream");
		}
	}

	static void validatePicture(Path work, Path video) throws IOException, InterruptedException {
		validatePicture(work, video, EditorResolution.HD);
	}

	static void validatePicture(Path work, Path video, EditorResolution resolution) throws IOException, InterruptedException {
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

	static Font prepareTitleFont(Path work) throws IOException, InterruptedException {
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

	static void clear(Path work) throws IOException {
		try (var paths = Files.list(work)) {
			for (var path : paths.toList()) Files.deleteIfExists(path);
		}
		Files.deleteIfExists(work);
	}

	static void run(Path work, List<String> command, int timeout) throws IOException, InterruptedException {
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

	static void writeBounded(InputStream input, Path path, long limit) throws IOException {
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
