package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.service.MediaProcess;

/** Isolated, bounded, offline inference. Project text never becomes a shell argument. */
public final class EditorWorker {
	private EditorWorker() {}

	private static final Path HOME = Files.isDirectory(Path.of("/opt/hype-editor"))
			? Path.of("/opt/hype-editor") : Path.of(System.getProperty("user.home"), ".local/share/hype-video-studio/runtime/editor");
	private static final Path PYTHON = HOME.resolve("venv/bin/python");
	private static final Path SCRIPT = Path.of("tools/editor/editor.py").toAbsolutePath();

	public static boolean available() {
		return Files.isExecutable(PYTHON) && Files.isRegularFile(SCRIPT);
	}

	public static void run(Path work, String task, String request, Path input) throws IOException, InterruptedException {
		Files.writeString(work.resolve("request.json"), request);
		var args = new ArrayList<>(List.of(PYTHON.toString(), "-I", "-B", SCRIPT.toString(), task));
		if (input != null) args.add(input.toAbsolutePath().toString());
		MediaProcess.run(work, args, input == null ? 100 : 180);
	}

	public static Path redact(Path work, Path input, List<StudioTimeline.Clip> clips) throws IOException, InterruptedException {
		var ranges = clips.stream().filter(c -> c.look() != null && c.look().mosaic() == StudioTimeline.Mosaic.FACES)
				.map(c -> "[" + c.sourceInFrame() + "," + c.sourceOutFrame() + "]").toList();
		if (ranges.isEmpty()) return input;
		try {
			run(work, "faces", ranges.stream().collect(Collectors.joining(",", "{\"ranges\":[", "]}")), input);
			return work.resolve("redacted.mp4");
		} catch (IOException failed) {
			if (Files.exists(work.resolve("no-faces"))) throw new NoFaces();
			throw failed;
		}
	}

	public static final class NoFaces extends RuntimeException {}
}
