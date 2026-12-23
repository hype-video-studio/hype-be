package com.trendswhat.hypebe.studio.service;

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
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.studio.domain.GenerationProvider;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;
import static com.trendswhat.hypebe.studio.service.ReferenceImages.fitReference;
import static com.trendswhat.hypebe.studio.service.ReferenceImages.portraitJpeg;
import static com.trendswhat.hypebe.studio.service.ReferenceImages.readLocalPhoto;
import static com.trendswhat.hypebe.studio.service.ReferenceImages.referenceJpeg;

@Component
public class StudioFiles {
	public static final long MAX_ASSET_BYTES = 100_000_000;
	private final RestClient web = StudioHttp.client(Duration.ofSeconds(30))
			.defaultHeader("User-Agent", "HypeStudio/1.0 (contact@trendswhat.com)").build();
	private final Path root = Path.of("build", "studio-media").toAbsolutePath();

	public Path folder(UUID flow) {
		return root.resolve(flow.toString());
	}

	public void copyProject(UUID sourceId, UUID id) throws IOException {
		copyProject(sourceId, id, StudioFiles::projectAsset);
	}

	// Only server-resolved UUIDs enter here. Never follow a symlink out of the project's tree.
	public void purgeProject(UUID id) throws IOException {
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

	public Path originalFootage(UUID id) {
		return video(id).resolveSibling(".motion-source.mp4");
	}

	Path originalMaster(UUID id) {
		return video(id).resolveSibling(".motion-source-fhd.mp4");
	}

	// A different preview, including a later version, must never pick up the old master.
	public static Path localMaster(Path preview) throws IOException {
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
			linkRenditionAsset(photo(id, cut.photo()), photo(flow, cut.photo()), linked);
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

	public void copyStoryboard(Studio.Job job, UUID id) throws IOException {
		var inputs = new java.util.HashSet<Path>();
		for (var cut : job.script().cuts()) inputs.add(photo(job.id(), cut.photo()));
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

	public static boolean projectAsset(String name) {
		// Derived renders may be large and may reflect earlier, unsaved variations of this project.
		return !name.startsWith(".") && !name.endsWith(".tmp") && !name.endsWith(".waveform-v1")
				&& !name.startsWith("editor-frame-")
				&& !name.startsWith("editor-picture-") && !name.startsWith("editor-export-")
				&& !name.startsWith("editor-mix-") && !name.startsWith("editor-caption-") && !name.startsWith("editor-scenes-");
	}

	public Path photo(UUID flow, Studio.Photo photo) {
		return referenceFile(flow, photoKey(photo));
	}

	public static String photoKey(Studio.Photo photo) {
		return Studio.digest(photo.url().getBytes(StandardCharsets.UTF_8));
	}

	Path referenceFile(UUID flow, String key) {
		return folder(flow).resolve("reference-" + key + ".jpg");
	}

	Path referenceSigningKey() {
		return root.resolve(".reference-signing-key");
	}

	public String photoFingerprint(UUID flow, Studio.Photo photo) {
		try {
			var path = photo(flow, photo);
			return Files.isRegularFile(path) ? fingerprint(path) : null;
		} catch (IOException ex) {
			return null;
		}
	}

	public Path photoChoices(UUID flow, String revision, int index) {
		return folder(flow).resolve("choices-" + revision + "-" + index + ".json");
	}

	public Path video(UUID flow) {
		return folder(flow).resolve("video.mp4");
	}

	public Path video(UUID flow, UUID render) {
		return render == null ? video(flow) : folder(flow).resolve("video-" + render + ".mp4");
	}

	public Path clipThumbnail(UUID flow, Studio.Asset asset) throws IOException, InterruptedException {
		var source = generatedAsset(flow, asset);
		var version = Studio.digest(asset.contentHash().getBytes(StandardCharsets.UTF_8));
		var output = source.resolveSibling(source.getFileName() + "-" + version + ".jpg");
		if (Files.isRegularFile(output)) return output;
		if (!hasStoredAsset(flow, asset)) throw new IOException("Clip source is unavailable");
		return extractThumbnail(source, output, asset.segment().seconds() / 2.0, 320);
	}

	public Path videoThumbnail(Path source) throws IOException, InterruptedException {
		var output = source.resolveSibling(source.getFileName() + ".cover.jpg");
		if (!Files.isRegularFile(source)) throw new IOException("Video is unavailable");
		if (Files.isRegularFile(output) && Files.getLastModifiedTime(output).compareTo(Files.getLastModifiedTime(source)) >= 0) {
			return output;
		}
		return extractThumbnail(source, output, 0.5, 640);
	}

	private Path extractThumbnail(Path source, Path output, double seconds, int width) throws IOException, InterruptedException {
		var work = Files.createTempDirectory(source.getParent(), "thumbnail-");
		try {
			var frame = "frame.jpg";
			run(work, List.of("ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin",
					"-ss", Double.toString(seconds), "-threads", "1", "-i", source.toString(),
					"-frames:v", "1", "-vf", "scale=" + width + ":-2", "-threads", "1", frame), 15);
			Files.move(work.resolve(frame), output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return output;
		} finally {
			clear(work);
		}
	}

	public boolean savePhoto(UUID flow, Studio.Photo photo) {
		var destination = photo(flow, photo);
		if (photo.origin() != null) return Files.isRegularFile(destination);
		if (!PlacePhotos.allowedDownload(photo.url())) return false;
		if (Files.isRegularFile(destination)) return true;
		try {
			Files.createDirectories(destination.getParent());
			var temporary = Files.createTempFile(destination.getParent(), "source-", ".img");
			try {
				download(photo.url(), temporary, Studio.MAX_PHOTO_BYTES);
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

	public Studio.Photo generatedPhoto(UUID flow, String key) {
		var photo = Studio.Photo.local(Studio.PhotoOrigin.AI, key, null);
		var hash = photoFingerprint(flow, photo);
		return hash == null ? null : photo.withHash(hash);
	}

	public Studio.Photo saveLocalPhoto(UUID flow, InputStream input, Studio.PhotoOrigin origin, String inputKey) throws IOException {
		var folder = folder(flow);
		Files.createDirectories(folder);
		var work = Files.createTempDirectory(folder, "reference-upload-");
		try {
			var staged = work.resolve("original");
			writeBounded(input, staged, Studio.MAX_PHOTO_BYTES);
			var image = readLocalPhoto(staged);
			var jpeg = work.resolve("reference.jpg");
			Files.write(jpeg, referenceJpeg(fitReference(image, 2560)));
			var hash = fingerprint(jpeg);
			var photo = Studio.Photo.local(origin, inputKey == null ? hash : inputKey, hash);
			Files.move(jpeg, photo(flow, photo), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			return photo;
		} finally {
			clear(work);
		}
	}

	public byte[] storyboardPhoto(UUID flow, Studio.Photo photo) throws IOException {
		var jpg = fitReference(readLocalPhoto(photo(flow, photo), 1), 512);
		try (var bytes = new ByteArrayOutputStream()) {
			if (!ImageIO.write(jpg, "jpg", bytes)) throw new IOException("JPEG encoder is unavailable");
			return bytes.toByteArray();
		}
	}

	String videoFirstFrame(UUID flow, Studio.Photo photo) throws IOException {
		var cached = photo(flow, photo);
		if (!Files.isRegularFile(cached) && !savePhoto(flow, photo)) throw new IOException("Reference photo unavailable");
		return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(portraitJpeg(cached));
	}

	public Path audio(UUID flow, String id) {
		return folder(flow).resolve("audio-" + UUID.fromString(id) + ".mp3");
	}

	public String saveAudio(UUID flow, InputStream content) throws IOException, InterruptedException {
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

	public void removeAudio(UUID flow, String id) {
		if (id == null) return;
		try {
			Files.deleteIfExists(audio(flow, id));
		} catch (IOException ignored) {
			// The DB is the authority for which upload is attached to this studio.
		}
	}

	public Path editorAudio(UUID flow, UUID id) {
		return folder(flow).resolve("editor-audio-" + id + ".wav");
	}

	public Path editorExport(UUID flow, String id) {
		return folder(flow).resolve("editor-mix-" + id + ".mp4");
	}

	public Path editorCaptionFile(UUID flow, String id) {
		return folder(flow).resolve("editor-caption-" + id + ".vtt");
	}

	public Path editorPicture(UUID flow, String id) {
		return folder(flow).resolve("editor-picture-" + id + ".mp4");
	}

	public Path editorVisual(UUID flow, StudioVisual.Asset asset) {
		return folder(flow).resolve("editor-visual-" + asset.id()
				+ (asset.kind() == StudioVisual.Kind.PHOTO ? ".png" : ".mp4"));
	}

	public Path editorVisualThumbnail(UUID flow, StudioVisual.Asset asset) {
		var source = editorVisual(flow, asset);
		return asset.kind() == StudioVisual.Kind.PHOTO ? source : source.resolveSibling(source.getFileName() + ".jpg");
	}

	public Path generatedAsset(UUID flow, Studio.Asset asset) {
		var key = Studio.digest((asset.provider() + "\n" + asset.remoteId()).getBytes(StandardCharsets.UTF_8));
		return folder(flow).resolve("generated-" + key);
	}

	public boolean hasStoredAsset(UUID flow, Studio.Asset asset) throws IOException {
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

	public static String fingerprint(Path path) throws IOException {
		try (var input = new DigestInputStream(Files.newInputStream(path),
				java.security.MessageDigest.getInstance("SHA-256"))) {
			input.transferTo(OutputStream.nullOutputStream());
			return java.util.HexFormat.of().formatHex(input.getMessageDigest().digest());
		} catch (java.security.NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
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

	public static void writeBounded(InputStream input, Path path, long limit) throws IOException {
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
