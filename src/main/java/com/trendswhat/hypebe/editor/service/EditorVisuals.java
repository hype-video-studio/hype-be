package com.trendswhat.hypebe.editor.service;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.studio.service.LocalMovie;
import com.trendswhat.hypebe.studio.service.StudioFiles;

import static com.trendswhat.hypebe.studio.domain.Studio.MAX_PHOTO_BYTES;
import static com.trendswhat.hypebe.studio.service.MediaProcess.clear;
import static com.trendswhat.hypebe.studio.service.MediaProcess.run;
import static com.trendswhat.hypebe.studio.service.ReferenceImages.readLocalPhoto;
import static com.trendswhat.hypebe.studio.service.StudioFiles.writeBounded;

public final class EditorVisuals {
	private EditorVisuals() {}

	public static StudioVisual.Asset save(StudioFiles files, UUID flow, String name, StudioVisual.Kind kind, InputStream content)
			throws IOException, InterruptedException {
		return prepare(files, flow, name, kind, content, null).asset();
	}

	// Keep storage dimensions out of the public timeline schema. A mixed project
	// needs a full-size master if even one of the source files has that detail.
	public record PreparedVisual(StudioVisual.Asset asset, EditorResolution grid) {}

	public static PreparedVisual prepare(StudioFiles files, UUID flow, String name, StudioVisual.Kind kind, InputStream content, Path sound)
			throws IOException, InterruptedException {
		var folder = files.folder(flow);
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
				var asset = new StudioVisual.Asset(id, name, kind, StudioTimeline.TOTAL_FRAMES);
				Files.move(staged, files.editorVisual(flow, asset), StandardCopyOption.ATOMIC_MOVE);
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
					"-frames:v", Integer.toString(StudioTimeline.TOTAL_FRAMES), "-metadata:s:v", "rotate=0", "-map_metadata", "-1",
					"-c:v", "libx264", "-threads:v", "2", "-preset", "veryfast", "-pix_fmt", "yuv420p",
					"-crf", grid == EditorResolution.FHD ? "15" : "18", "-maxrate", "14M", "-bufsize", "28M",
					"-colorspace", "bt709", "-color_trc", "bt709", "-color_primaries", "bt709", "-color_range", "tv",
					staged.toString()), grid == EditorResolution.FHD ? 100 : 65);
			run(work, List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=nb_frames",
					"-of", "default=nw=1:nk=1", staged.toString()), 10);
			int frames = Integer.parseInt(Files.readString(work.resolve("process.out")).strip());
			if (frames < 1 || frames > StudioTimeline.TOTAL_FRAMES) throw new IOException("Unsupported MP4 duration");
			if (sound != null) sourceSound(work, sound, frames);
			var asset = new StudioVisual.Asset(id, name, kind, frames);
			run(work, List.of("ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i", staged.toString(),
					"-frames:v", "1", "-vf", containedScale(240, 426), "-threads", "1", "poster.jpg"), 15);
			Files.move(staged, files.editorVisual(flow, asset), StandardCopyOption.ATOMIC_MOVE);
			try {
				Files.move(work.resolve("poster.jpg"), files.editorVisualThumbnail(flow, asset), StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException error) {
				Files.deleteIfExists(files.editorVisual(flow, asset));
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
}
