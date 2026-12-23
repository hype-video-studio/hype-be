package com.trendswhat.hypebe.production.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.service.EditorAudioTracks;
import com.trendswhat.hypebe.generation.service.GeminiOmniVideoModel;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.studio.domain.ReferenceImageGenerator;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioReferences;
import org.springframework.stereotype.Component;

@Component
public class ProductionMedia {
	private final StudioFiles files;
	private final StudioReferences references;
	private final ReferenceImageGenerator images;

	ProductionMedia(StudioFiles files, StudioReferences references, ReferenceImageGenerator images) {
		this.files = files;
		this.references = references;
		this.images = images;
	}

	Studio.Photo reference(UUID id, Production p, int i) throws IOException {
		var scene = p.plan.cuts().get(i);
		if (!scene.reference()) return null;
		if (!p.general) {
			var matches = references.storyboardPhotos(id, List.of(scene.place()));
			if (!matches.isEmpty()) return matches.getFirst().photo();
		}
		if (!images.available()) return null;
		var key = Studio.digest((images.id() + "\n" + scene.prompt()).getBytes(StandardCharsets.UTF_8));
		var cached = files.generatedPhoto(id, key);
		if (cached != null) return cached;
		return files.saveLocalPhoto(id, new ByteArrayInputStream(images.generateScene(scene.cut(i))), Studio.PhotoOrigin.AI, key);
	}

	public Path clip(UUID id, int i) { return files.video(id).resolveSibling("promo-cut-" + (i+1) + ".mp4"); }
	public Path preview(UUID id) { return files.video(id).resolveSibling("promo-final.mp4"); }

	void download(UUID id, Production p, GeminiOmniVideoModel model, GeminiOmniVideoModel.Key key) throws IOException {
		var target = clip(id, p.index);
		Files.createDirectories(target.getParent());
		var temp = Files.createTempDirectory(target.getParent(), "download-");
		try {
			var file = temp.resolve("clip.mp4");
			model.retrieve(p.ticket, key, file);
			Files.move(file, target, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			MediaProcess.clear(temp);
		}
	}

	StudioAudio.Media soundtrack(UUID id, byte[] audio) throws IOException, InterruptedException {
		var media = EditorAudioTracks.save(files, id, "Lyria 4 · 프로모션 음악", new ByteArrayInputStream(audio));
		if (media.durationFrames() < StudioTimeline.TOTAL_FRAMES) {
			Files.deleteIfExists(files.editorAudio(id, media.id()));
			throw new IOException("Short soundtrack");
		}
		return media;
	}

	// The editor uses the location-sound master plus a separate music clip. Only the preview bakes in music.
	void mix(UUID id, StudioAudio.Media score) throws IOException, InterruptedException {
		var master = files.video(id);
		var work = Files.createTempDirectory(master.getParent(), "promo-");
		try {
			StringBuilder graph = new StringBuilder();
			for (int i = 0; i < 2; i++) {
				MediaProcess.run(work, List.of("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries",
						"stream=index", "-of", "csv=p=0", clip(id, i).toString()), 15);
				boolean silent = Files.readString(work.resolve("process.out")).isBlank();
				graph.append("[" + i + ":v]fps=24,scale=720:1280,setsar=1,tpad=stop_mode=clone:stop_duration=1,trim=duration=15,setpts=PTS-STARTPTS[v" + i + "];");
				graph.append(silent ? "anullsrc=r=48000:cl=stereo," : "[" + i + ":a]aresample=48000,aformat=channel_layouts=stereo,apad,");
				graph.append("atrim=duration=15,asetpts=PTS-STARTPTS[a" + i + "];");
			}
			graph.append("[v0][a0][v1][a1]concat=n=2:v=1:a=1[v][a]");
			MediaProcess.run(work, List.of("ffmpeg", "-nostdin", "-v", "error", "-i", clip(id, 0).toString(),
					"-i", clip(id, 1).toString(), "-filter_complex", graph.toString(), "-map", "[v]", "-map", "[a]",
					"-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-c:a", "aac",
					"-movflags", "+faststart", "master.mp4"), 150);
			var output = work.resolve("master.mp4");
			if (score != null) {
				MediaProcess.run(work, List.of("ffmpeg", "-nostdin", "-v", "error", "-i", "master.mp4",
						"-i", files.editorAudio(id, score.id()).toString(), "-filter_complex",
						"[1:a]atrim=duration=30,volume=0.32,afade=t=in:d=0.5,afade=t=out:st=28.5:d=1.5[bg];"
						+ "[0:a][bg]amix=inputs=2:duration=first:normalize=0,alimiter=limit=0.95:latency=1[mix]",
						"-map", "0:v", "-map", "[mix]", "-c:v", "copy", "-c:a", "aac", "-t", "30", "-movflags", "+faststart", "preview.mp4"), 60);
				Files.move(work.resolve("preview.mp4"), preview(id), StandardCopyOption.ATOMIC_MOVE);
			}
			Files.move(output, master, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			MediaProcess.clear(work);
		}
	}
}
