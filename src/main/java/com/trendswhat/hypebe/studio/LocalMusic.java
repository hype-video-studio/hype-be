package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** The installed ACE-Step CLI needs no listener, credentials, or network access. */
@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalMusic {
	static final int MINIMUM_MIB = 2304;
	private final java.util.concurrent.locks.ReentrantLock synthesizer = new java.util.concurrent.locks.ReentrantLock();
	private static final String SYNTH = "acestep-v15-turbo-Q4_K_M.gguf";
	private static final List<String> WEIGHTS = List.of(SYNTH, "Qwen3-Embedding-0.6B-Q8_0.gguf", "vae-BF16.gguf");
	private static final Map<String, Style> STYLES = Map.of(
			"물결 산책", new Style(96, "Breezy seaside acoustic pop, fingerpicked guitar, warm bass and a bright bell melody"),
			"도시의 밤", new Style(88, "Night city lights, mellow lo-fi hip hop, jazzy Rhodes chords and rounded bass"),
			"숲 사이로", new Style(80, "A tranquil forest walk, flowing harp, soft flute and delicate strings"),
			"기와 너머", new Style(72, "A quiet Korean palace courtyard, delicate gayageum and airy bamboo flute"),
			"골목 카페", new Style(112, "Sunny cafe jazz, swinging piano trio, walking upright bass and warm electric guitar"),
			"달려가는 길", new Style(128, "Energetic road trip indie pop, rhythmic guitar and punchy synth bass"),
			"한 장의 기억", new Style(88, "Nostalgic cinematic music, lyrical piano and expressive strings"),
			"여행 노트", new Style(96, "Warm acoustic travel soundtrack, fingerpicked guitar and piano, bright and peaceful"),
			"해 질 무렵", new Style(72, "Golden sunset travel film, intimate felt piano, mellow cello and warm tape ambience"));
	record Style(int bpm, String description) {}

	private final ObjectMapper json;
	private final Path binary;
	private final Path models;

	@Autowired
	LocalMusic(ObjectMapper json) {
		this(json, Path.of(System.getProperty("user.home"), ".cache", "hype-toolchain", "ace-gguf"));
	}

	LocalMusic(ObjectMapper json, Path root) {
		this.json = json;
		this.binary = root.resolve("build/ace-synth").toAbsolutePath();
		this.models = root.resolve("models").toAbsolutePath();
	}

	boolean installed() {
		return Files.isRegularFile(binary) && Files.isExecutable(binary)
				&& WEIGHTS.stream().map(models::resolve).allMatch(p -> Files.isRegularFile(p) && Files.isReadable(p));
	}

	static boolean supports(String style) {
		return style != null && STYLES.containsKey(style);
	}

	// Use the local process host's available memory, including reclaimable cache.
	int availableMiB() {
		try (var lines = Files.lines(Path.of("/proc/meminfo"))) {
			return lines.filter(line -> line.startsWith("MemAvailable:"))
					.mapToInt(line -> Integer.parseInt(line.strip().split("\\s+")[1]) / 1024).findFirst().orElse(-1);
		} catch (IOException | NumberFormatException unavailable) {
			return -1;
		}
	}

	static Map<String, Object> request(String style, boolean percussion) {
		var chosen = STYLES.get(style);
		if (chosen == null) throw new IllegalArgumentException("Unknown music style");
		var prompt = chosen.description() + (percussion ? ", tasteful drums." : ". No drums or percussion.")
				+ " Instrumental travel soundtrack with a gentle ending. No singing, humming or speech.";
		return Map.of("caption", prompt, "lyrics", "[Instrumental]", "bpm", chosen.bpm(), "vocal_language", "unknown",
				"duration", Studio.TOTAL_SECONDS, "output_format", "mp3", "synth_model", SYNTH, "inference_steps", 8,
				"seed", ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE));
	}

	// The CLI only receives an installed preset. A script or edited caption cannot become a model prompt.
	static Studio.Script withPreset(Studio.Script script, Studio.Selection selection) {
		if (selection.audioMode() != Studio.AudioMode.INSTRUMENTAL || supports(script.musicStyle())) return script;
		var topic = String.join(" ", script.title(), String.join(" ", selection.itinerary()),
				java.util.Objects.requireNonNullElse(script.musicStyle(), "")).toLowerCase(java.util.Locale.ROOT);
		var style = topic.matches(".*(노을|일몰|저녁|sunset).*") ? "해 질 무렵"
				: topic.matches(".*(야경|밤|night).*") ? "도시의 밤"
				: topic.matches(".*(맛집|카페|시장|jazz).*") ? "골목 카페"
				: topic.matches(".*(바다|해변|해수욕장|항구|sea).*") ? "물결 산책"
				: topic.matches(".*(궁|한옥|사찰|고궁|기와|가야금).*") ? "기와 너머"
				: topic.matches(".*(숲|휴양림|계곡|forest).*") ? "숲 사이로" : "여행 노트";
		return new Studio.Script(script.title(), style, script.cuts(), script.destination(), script.titleCaptions());
	}

	byte[] compose(String style, boolean percussion) throws IOException, InterruptedException {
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
