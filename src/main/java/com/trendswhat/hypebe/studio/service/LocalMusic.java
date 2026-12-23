package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** The installed ACE-Step CLI needs no listener, credentials, or network access. */
@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalMusic {
	public static final int MINIMUM_MIB = 2304;
	private final java.util.concurrent.locks.ReentrantLock synthesizer = new java.util.concurrent.locks.ReentrantLock();
	private static final String SYNTH = "acestep-v15-turbo-Q4_K_M.gguf";
	private static final List<String> WEIGHTS = List.of(SYNTH, "Qwen3-Embedding-0.6B-Q8_0.gguf", "vae-BF16.gguf");
	private final ObjectMapper json;
	private final Path binary;
	private final Path models;

	@Autowired
	LocalMusic(ObjectMapper json) {
		this(json, Path.of(System.getProperty("user.home"), ".cache", "hype-toolchain", "ace-gguf"));
	}

	public LocalMusic(ObjectMapper json, Path root) {
		this.json = json;
		this.binary = root.resolve("build/ace-synth").toAbsolutePath();
		this.models = root.resolve("models").toAbsolutePath();
	}

	public boolean installed() {
		return Files.isRegularFile(binary) && Files.isExecutable(binary)
				&& WEIGHTS.stream().map(models::resolve).allMatch(p -> Files.isRegularFile(p) && Files.isReadable(p));
	}

	// Use the local process host's available memory, including reclaimable cache.
	public int availableMiB() {
		try (var lines = Files.lines(Path.of("/proc/meminfo"))) {
			return lines.filter(line -> line.startsWith("MemAvailable:"))
					.mapToInt(line -> Integer.parseInt(line.strip().split("\\s+")[1]) / 1024).findFirst().orElse(-1);
		} catch (IOException | NumberFormatException unavailable) {
			return -1;
		}
	}

	public static Map<String, Object> request(String style, boolean percussion) {
		var chosen = MusicPresets.find(style);
		if (chosen == null) throw new IllegalArgumentException("Unknown music style");
		var prompt = chosen.description() + (percussion ? ", tasteful drums." : ". No drums or percussion.")
				+ " Instrumental travel soundtrack with a gentle ending. No singing, humming or speech.";
		return Map.of("caption", prompt, "lyrics", "[Instrumental]", "bpm", chosen.bpm(), "vocal_language", "unknown",
				"duration", Studio.TOTAL_SECONDS, "output_format", "mp3", "synth_model", SYNTH, "inference_steps", 8,
				"seed", ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE));
	}

	public byte[] compose(String style, boolean percussion) throws IOException, InterruptedException {
		synthesizer.lockInterruptibly();
		try {
			int memory = availableMiB();
			if (!installed() || (memory >= 0 && memory < MINIMUM_MIB)) throw new IOException("Music unavailable");
			return synthesize(style, percussion);
		} finally {
			synthesizer.unlock();
		}
	}

	private byte[] synthesize(String style, boolean percussion) throws IOException, InterruptedException {
		var work = Files.createTempDirectory("hype-music-");
		try {
			Files.write(work.resolve("music.json"), json.writeValueAsBytes(request(style, percussion)));
			MediaProcess.run(work, List.of(binary.toString(), "--models", models.toString(), "--device", "CPU",
					"--request", "music.json", "--vae-chunk", "448", "--vae-overlap", "32", "--no-batch-cfg"), 600);
			var output = work.resolve("music0.mp3");
			if (Files.size(output) < 1024 || Files.size(output) > 2_000_000) throw new IOException("Invalid music size");
			MediaProcess.run(work, List.of("ffprobe", "-v", "error", "-protocol_whitelist", "file,pipe",
					"-select_streams", "a:0", "-show_entries", "stream=codec_name,duration",
					"-of", "csv=p=0", "music0.mp3"), 10);
			var meta = Files.readString(work.resolve("process.out")).strip().split(",");
			if (meta.length != 2 || !meta[0].equals("mp3") || !(Math.abs(Double.parseDouble(meta[1]) - Studio.TOTAL_SECONDS) < 0.25))
				throw new IOException("Invalid music output");
			return Files.readAllBytes(output);
		} finally {
			MediaProcess.clear(work);
		}
	}
}
