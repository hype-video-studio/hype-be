package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.domain.PortraitCamera;
import com.trendswhat.hypebe.studio.domain.PortraitCamera.Move;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Only normalized assets, never user file names or user text, enter the filter graph. */
@Component
public class LocalMovie {
	@FunctionalInterface public interface Publish {
		void accept(Path ready, Path target) throws IOException;
	}

	public record Shot(Path source, boolean video, int seconds, String credit, Path sound, PortraitCamera.View framing) {
		public Shot(Path source, boolean video, int seconds, String credit, Path sound) { this(source, video, seconds, credit, sound, null); }
		public Shot(Path source, boolean video, int seconds, String credit) { this(source, video, seconds, credit, null); }
		Shot(Path source, boolean video, int seconds) { this(source, video, seconds, null); }

		public Shot {
			if (video && framing != null) throw new IllegalArgumentException("Cannot move an existing video as a photo");
			if (seconds < 1 || seconds > Studio.TOTAL_SECONDS) throw new IllegalArgumentException();
		}
	}

	private final StudioFiles files;
	LocalMovie(StudioFiles files) { this.files = files; }

	public static List<Integer> boundaries(int count) {
		if (count < 1 || count > Studio.MAX_CUTS) throw new IllegalArgumentException();
		return java.util.stream.IntStream.rangeClosed(0, count).map(i -> Math.round(i * 30f / count)).boxed().toList();
	}

	static void resource(String name, Path target) throws IOException {
		try (var in = new ClassPathResource("studio/" + name).getInputStream()) {
			Files.copy(in, target);
		}
	}

	private static String photoMove(int frames) {
		// zoompan rounds the crop to whole chroma samples. At a slow pace that
		// freezes the frame between jumps. Resample from the original each time.
		int last = frames - 1;
		// Removing 1.69% at each edge yields the same 1.035x final framing.
		String x = "W*0.0169*on/" + last, y = "H*0.0169*on/" + last;
		return "trim=end_frame=1,loop=loop=" + last + ":size=1:start=0,"
				+ "perspective=eval=frame:interpolation=cubic:sense=source"
				+ ":x0=" + x + ":y0=" + y + ":x1=W-" + x + ":y1=" + y
				+ ":x2=" + x + ":y2=H-" + y + ":x3=W-" + x + ":y3=H-" + y + ",";
	}

	private static String credit(int index, EditorResolution grid) {
		return "drawtext=fontfile=" + TravelVideoTitles.FONT_FILE
				+ ":textfile=source-" + index + ".txt:expansion=none:fontsize=" + grid.pixels(16)
				+ ":fontcolor=white:box=1:boxcolor=black@0.55:boxborderw=" + grid.pixels(6)
				+ ":x=" + grid.pixels(30) + ":y=h-" + grid.pixels(70);
	}

	// Convert each input before overlay/concat. A tag alone would change the
	// appearance of earlier untagged (BT.601) local shots on HD displays.
	public static final String SDR = ":out_color_matrix=bt709:out_range=tv";

	private static void encoder(List<String> args, EditorResolution grid, String quality, String name) {
		if (grid == EditorResolution.FHD) args.addAll(List.of("-maxrate", "26M", "-bufsize", "52M"));
		args.addAll(List.of("-t", "30", "-r", "24", "-c:v", "libx264", "-threads:v", "3", "-preset", "veryfast",
				"-crf", grid == EditorResolution.FHD ? "15" : quality, "-bf", "0", "-pix_fmt", "yuv420p",
				"-colorspace", "bt709", "-color_trc", "bt709", "-color_primaries", "bt709", "-color_range", "tv",
				"-video_track_timescale", "12288", "-movflags", "+faststart", name));
	}

	// Crop once before scaling, then sample subpixel coordinates at the output frame rate.
	static String portraitFilter(PortraitCamera.View view, int frames, EditorResolution grid) {
		if (!view.valid() || frames < 2 || frames > StudioTimeline.TOTAL_FRAMES) throw new IllegalArgumentException();
		int position = view.position();
		var move = view.move();
		int last = frames - 1;
		String base = "trim=end_frame=1,setsar=1,crop=w='min(iw,ih*9/16)':h='min(ih,iw*16/9)'"
				+ ":x=(iw-ow)*" + position + "/100:y=(ih-oh)*" + position + "/100:exact=1,"
				+ "scale=" + grid.width + ":" + grid.height + ":flags=lanczos+accurate_rnd" + SDR + ",setsar=1,"
				+ "format=yuv420p,loop=loop=" + last + ":size=1:start=0,";
		if (move == Move.STILL) return base;
		// The same easing and crop margins are used by the browser preview.
		String t = "(0.5-0.5*cos(PI*on/" + last + "))";
		if (move == Move.PULL || move == Move.LEFT) t = "(1-" + t + ")";
		boolean pan = move == Move.LEFT || move == Move.RIGHT;
		String x = pan ? "W*0.08*" + t : "W*0.035*" + t;
		String right = pan ? "W*0.92+" + x : "W-" + x;
		String y = pan ? "H*0.04" : "H*0.035*" + t;
		return base + "perspective=eval=frame:interpolation=cubic:sense=source"
				+ ":x0=" + x + ":y0=" + y + ":x1=" + right + ":y1=" + y
				+ ":x2=" + x + ":y2=H-" + y + ":x3=" + right + ":y3=H-" + y + ",";
	}

	static List<String> arguments(List<Shot> shots, Path music) {
		return arguments(shots, music, EditorResolution.HD);
	}

	static List<String> arguments(List<Shot> shots, Path music, EditorResolution grid) {
		String size = grid.width + ":" + grid.height;
		if (shots.isEmpty() || shots.size() > Studio.MAX_CUTS || shots.stream().mapToInt(Shot::seconds).sum() != Studio.TOTAL_SECONDS)
			throw new IllegalArgumentException("Invalid project length");
		var args = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-filter_complex_threads", "2"));
		var graph = new StringBuilder();
		for (int i = 0; i < shots.size(); i++) {
			var shot = shots.get(i);
			args.addAll(List.of("-threads", "1", "-protocol_whitelist", "file,pipe"));
			if (shot.video()) args.addAll(List.of("-stream_loop", "-1"));
			args.addAll(List.of("-i", shot.source().toString()));
			int frames = shot.seconds() * StudioTimeline.FRAMES_PER_SECOND;
			// Keep wide pictures intact. A low-resolution blurred copy fills the unused space.
			graph.append("[").append(i).append(":v]");
			if (shot.framing() != null) {
				graph.append(portraitFilter(shot.framing(), frames, grid));
			} else {
				if (shot.video()) graph.append("trim=end_frame=").append(frames).append(",");
				graph.append("setsar=1,split[back").append(i).append("][front").append(i).append("];")
					.append("[back").append(i).append("]scale=90:160:force_original_aspect_ratio=increase" + SDR + ",format=yuv420p,crop=90:160,")
					.append("gblur=sigma=7,eq=brightness=-0.18,scale=").append(size).append(SDR).append(",setsar=1[bg").append(i).append("];")
					.append("[front").append(i).append("]scale=").append(size).append(":force_original_aspect_ratio=decrease:force_divisible_by=2")
					.append(SDR).append(",setsar=1[fg").append(i).append("];")
					.append("[bg").append(i).append("][fg").append(i).append("]overlay=(W-w)/2:(H-h)/2:shortest=1,format=yuv420p,");
				if (!shot.video()) graph.append(photoMove(frames));
			}
			if (shot.credit() != null) graph.append(credit(i, grid)).append(',');
			graph.append("setsar=1,settb=1/24,setpts=N[v").append(i).append("];");
		}
		for (int i = 0; i < shots.size(); i++) graph.append("[v").append(i).append(']');
		graph.append("concat=n=").append(shots.size()).append(":v=1:a=0,settb=1/24,setpts=N[v]");
		boolean location = music == null && shots.stream().anyMatch(shot -> shot.sound() != null);
		if (location) StudioLocationSound.addTrack(shots, args, graph);
		if (music != null) args.addAll(List.of("-stream_loop", "-1", "-i", music.toString()));
		args.addAll(List.of("-filter_complex", graph.toString(), "-map", "[v]"));
		if (music != null) args.addAll(List.of("-map", shots.size() + ":a:0", "-af", "atrim=duration=30,afade=t=out:st=29:d=1",
				"-c:a","aac","-ar","48000","-ac","2","-b:a","160k"));
		else if (location) args.addAll(List.of("-map", "[sound]", "-c:a", "aac", "-threads:a", "1",
				"-ar", "48000", "-ac", "2", "-b:a", "160k"));
		else args.add("-an");
		encoder(args, grid, "19", "ready.mp4");
		return args;
	}

	// On a finished movie replace only the chosen intervals. Do not rebuild earlier
	// generations, uploaded clips or sample footage from stills. Retain the audio stream.
	static List<String> replaceShots(List<Shot> shots, Path original) {
		return replaceShots(shots, original, EditorResolution.HD);
	}

	static List<String> replaceShots(List<Shot> shots, Path original, EditorResolution grid) {
		if (shots.isEmpty() || shots.size() > Studio.MAX_CUTS || shots.stream().mapToInt(Shot::seconds).sum() != Studio.TOTAL_SECONDS)
			throw new IllegalArgumentException("Invalid project length");
		var args = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-filter_complex_threads", "2",
				"-threads", "2", "-protocol_whitelist", "file,pipe", "-i", original.toString()));
		String scale = "scale=" + grid.width + ":" + grid.height + ":flags=lanczos+accurate_rnd" + SDR;
		var graph = new StringBuilder("[0:v:0]fps=24,").append(scale).append(",setsar=1,settb=1/24,setpts=N[v0]");
		int stream = 0, start = 0;
		for (int i = 0; i < shots.size(); i++) {
			var shot = shots.get(i);
			int end = start + shot.seconds();
			if (shot.video() || shot.framing() != null) {
				stream++;
				args.addAll(List.of("-threads", "1", "-protocol_whitelist", "file,pipe", "-i", shot.source().toString()));
				graph.append(";[").append(stream).append(":v:0]");
				if (shot.framing() != null) graph.append(portraitFilter(shot.framing(), shot.seconds() * 24, grid));
				else graph.append("fps=24,trim=end_frame=").append(shot.seconds() * 24).append(',').append(scale).append(',');
				graph.append("setsar=1,settb=1/24,setpts=N+").append(start * 24);
				if (shot.credit() != null) graph.append(',').append(credit(i, grid));
				graph.append("[shot").append(stream).append("];[v").append(stream - 1).append("][shot")
						.append(stream).append("]overlay=enable='gte(t,").append(start).append(")*lt(t,").append(end)
						.append(")'[v").append(stream).append("]");
			}
			start = end;
		}
		if (stream == 0) throw new IllegalArgumentException("No replacement");
		args.addAll(List.of("-filter_complex", graph.toString(), "-map", "[v" + stream + "]", "-map", "0:a:0?", "-c:a", "copy"));
		encoder(args, grid, "18", "ready.mp4");
		return args;
	}

	public void compose(UUID id, List<Shot> shots, Path ownMusic, EditorResolution grid)
			throws IOException, InterruptedException {
		compose(id, shots, ownMusic, grid, (ready, target) ->
				Files.move(ready, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
	}

	public void compose(UUID id, List<Shot> shots, Path ownMusic, Publish publish)
			throws IOException, InterruptedException {
		compose(id, shots, ownMusic, EditorResolution.HD, publish);
	}

	// The editor keeps its HD clock and preview. Save the full-quality source alongside
	// the preview in the same private project, before the publishing transaction.
	private static Path preview(Path work, Path master, Path target) throws IOException, InterruptedException {
		var args = new ArrayList<>(List.of("ffmpeg", "-v", "error", "-nostdin", "-filter_threads", "2",
				"-threads", "2", "-i", master.toString(), "-map", "0:v:0", "-map", "0:a:0?", "-c:a", "copy",
				"-vf", "scale=720:1280:flags=lanczos+accurate_rnd" + SDR + ",setsar=1"));
		encoder(args, EditorResolution.HD, "18", "preview.mp4");
		MediaProcess.run(work, args, 100);
		var preview = work.resolve("preview.mp4");
		MediaProcess.validatePicture(work, preview);
		MediaProcess.validateEditorClock(work, preview);
		Files.createLink(target.resolveSibling(StudioFiles.localMaster(preview).getFileName()), master);
		return preview;
	}

	public void compose(UUID id, List<Shot> shots, Path ownMusic, EditorResolution requested, Publish publish)
			throws IOException, InterruptedException {
		var target = files.video(id);
		var work = Files.createTempDirectory(target.getParent(), "compose-");
		try {
			if (shots.stream().anyMatch(shot -> shot.credit() != null)) {
				MediaProcess.prepareTitleFont(work);
				for (int i = 0; i < shots.size(); i++) {
					if (shots.get(i).credit() != null)
						Files.writeString(work.resolve("source-" + i + ".txt"), shots.get(i).credit());
				}
			}
			var original = files.originalFootage(id);
			boolean replace = Files.isRegularFile(original);
			var grid = requested;
			if (replace && Files.isRegularFile(files.originalMaster(id))) {
				original = files.originalMaster(id);
				grid = EditorResolution.FHD;
			}
			MediaProcess.run(work, replace ? replaceShots(shots, original, grid) : arguments(shots, ownMusic, grid),
					grid == EditorResolution.HD ? 100 : 180);
			Path staged = work.resolve("ready.mp4");
			MediaProcess.validatePicture(work, staged, grid);
			MediaProcess.validateEditorClock(work, staged);
			if (grid == EditorResolution.FHD) staged = preview(work, staged, target);
			publish.accept(staged, target);
		} finally {
			MediaProcess.clear(work);
		}
	}

	public Studio.Photo cover(UUID id, Path source) throws IOException {
		var image = javax.imageio.ImageIO.read(source.toFile());
		if (image == null) throw new IOException("No cover");
		var rgb = new java.awt.image.BufferedImage(image.getWidth(),image.getHeight(),java.awt.image.BufferedImage.TYPE_INT_RGB);
		var g = rgb.createGraphics();
		try { g.drawImage(image,0,0,null); } finally { g.dispose(); }
		byte[] bytes = ReferenceImages.referenceJpeg(rgb);
		String hash = Studio.digest(bytes);
		var photo = Studio.Photo.local(Studio.PhotoOrigin.UPLOAD, hash, hash);
		Files.write(files.photo(id, photo), bytes);
		return photo;
	}

	public Studio.Script sample(UUID id, String title) throws IOException {
		resource("gyeongju.mp4", files.video(id));
		var names = List.of("문무대왕릉","대릉원","첨성대","교촌마을","불국사","동궁과 월지","월정교");
		var lines = List.of("파도가 여는 아침","초록이 그린 곡선","하늘을 읽던 자리","지붕 사이로 난 길","나무 그늘에 쉬어 가요","물 위에 비친 궁궐","다리를 건너, 다시 경주");
		int[] times = {0,4,9,13,16,20,24,30};
		var cuts = new ArrayList<Studio.Cut>();
		for (int i = 0; i < names.size(); i++) {
			String credit = i == 4 ? "국립공원공단" : "한국관광공사";
			var photo = new Studio.Photo("urn:hype:sample:gyeongju:" + i, "/edit/gyeongju-credits.txt",credit,
					"촬영 원본과 음악 출처",null,null,null);
			resource("frame-"+i+".jpg",files.photo(id, photo));
			cuts.add(new Studio.Cut(lines.get(i), "경주 "+names.get(i), names.get(i)+"의 풍경을 담은 샘플 영상.",
					"기존 촬영본에서 구간을 골라 연결합니다.", null, photo, times[i],times[i+1],false));
		}
		return new Studio.Script(title, "경주 여행 필름 연주곡", cuts);
	}
}
