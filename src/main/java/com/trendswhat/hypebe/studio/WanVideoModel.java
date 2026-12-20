package com.trendswhat.hypebe.studio;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.springframework.ai.model.AbstractResponseMetadata;
import org.springframework.ai.model.Model;
import org.springframework.ai.model.ModelOptions;
import org.springframework.ai.model.ModelRequest;
import org.springframework.ai.model.ModelResponse;
import org.springframework.ai.model.ModelResult;
import org.springframework.ai.model.ResponseMetadata;
import org.springframework.ai.model.ResultMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Optional on-machine Spring AI model. Configuration is read from disk only, never from the browser. */
@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class WanVideoModel implements Model<WanVideoModel.Request, WanVideoModel.Response> {
	private static final Set<String> EVENTS = Set.of("START", "TEXT", "IMAGE", "DENOISE", "COARSE", "REFINE", "DECODE");
	private final Installation installation;
	private final ObjectMapper json;

	enum Profile {
		COMPACT(49, "Wan 2.1"), DETAIL(65, "Wan 2.1"), CINEMA(81, "Wan 2.2"), STAGED(65, "Wan 2.2"),
		STAGED_HD(29, "Wan 2.2 · 720p"), STAGED_HD_45(45, "Wan 2.2 · 720p 45장"),
		STAGED_FHD_AREA(49, "Wan 2.2 · FHD 부분 동작");
		final int frames;
		final String model;
		Profile(int frames, String model) {
			this.frames = frames;
			this.model = model;
		}
	}

	record Installation(String binary, String work, String script, String comfy, List<String> roots) {}
	/** MiB thresholds from the runner. Only profiles(), never these hints, authorizes a request. */
	record Requirements(int memory, int ram, int free, int available, int commit, int loadBelow) {
		static Map<Profile, Requirements> read(JsonNode limits) {
			var result = new EnumMap<Profile, Requirements>(Profile.class);
			for (var profile : Profile.values()) {
				var entry = limits.path(profile.name());
				if (!entry.isObject()) continue;
				var need = new Requirements(entry.path("memory").asInt(0), entry.path("ram").asInt(0),
						entry.path("free").asInt(0), entry.path("available").asInt(0),
						entry.path("commit").asInt(0), entry.path("loadBelow").asInt(0));
				if (need.memory > 0 && need.ram > 0 && need.free > 0 && need.available > 0
						&& need.commit > 0 && need.loadBelow > 0 && need.loadBelow <= 100) {
					result.put(profile, need);
				}
			}
			return Map.copyOf(result);
		}
	}
	record Machine(String gpu, int memory, int free, int ram, int available, int load, List<Profile> profiles,
			List<Profile> installedProfiles, String problem, boolean enhancement, boolean cameraLock, boolean motionArea,
			Integer commit, Map<Profile, Requirements> requirements) {
		static Machine absent(String code) {
			return new Machine("", 0, 0, 0, 0, -1, List.of(), List.of(), code, false, false, false, null, Map.of());
		}

		static Machine fromProbe(ObjectMapper json, JsonNode state) {
			var profiles = List.of(json.treeToValue(state.get("profiles"), Profile[].class));
			// Older runners only report the profiles that can run right now.
			var installed = state.has("installedProfiles")
					? List.of(json.treeToValue(state.get("installedProfiles"), Profile[].class)) : profiles;
			int commit = state.path("commit").asInt(-1);
			return new Machine(state.path("gpu").asString(""), state.path("memory").asInt(0),
					state.path("free").asInt(0), state.path("ram").asInt(0), state.path("available").asInt(0),
					state.path("load").asInt(-1), profiles, installed, state.path("problem").asString(null),
					state.path("enhancement").asBoolean(false), state.path("cameraLock").asBoolean(false),
					state.path("motionArea").asBoolean(false), commit < 0 ? null : commit,
					Requirements.read(state.path("requirements")));
		}
	}
	record Options(Profile profile, long seed) implements ModelOptions {}
	record Instructions(String prompt, byte[] image) {}
	record Request(Instructions getInstructions, Options getOptions, Consumer<String> event, AtomicBoolean cancelled)
			implements ModelRequest<Instructions> {
		@Override public String toString() { return "Local Wan " + getOptions; }
	}
	static final class Metadata extends AbstractResponseMetadata implements ResponseMetadata, ResultMetadata {
		Metadata(Options options) {
			map.put("profile", options.profile().name());
			map.put("frames", options.profile().frames);
		}
	}
	record Clip(byte[] getOutput, Metadata getMetadata) implements ModelResult<byte[]> {}
	record Response(Clip getResult) implements ModelResponse<Clip> {
		@Override public List<Clip> getResults() { return List.of(getResult); }
		@Override public Metadata getMetadata() { return getResult.getMetadata(); }
	}
	static final class Busy extends RuntimeException {}
	static final class Failed extends RuntimeException {}

	@Autowired
	WanVideoModel(ObjectMapper json) {
		this(json, Path.of("hype-wan.json"));
	}

	WanVideoModel(ObjectMapper json, Path config) {
		this.json = json;
		Installation local = null;
		if (Files.isRegularFile(config)) {
			try { local = json.readValue(Files.readAllBytes(config), Installation.class); }
			catch (IOException | RuntimeException ignored) { /* Keep the browser and external choices available. */ }
		}
		installation = local;
	}

	Machine inspect() {
		if (installation == null) return Machine.absent("NOT_INSTALLED");
		try {
			return Machine.fromProbe(json, json.readTree(execute(null)));
		} catch (Exception failure) {
			if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
			return Machine.absent("UNAVAILABLE");
		}
	}

	@Override public Response call(Request request) {
		if (request.cancelled().get() || installation == null) throw new Failed();
		try {
			return new Response(new Clip(execute(request), new Metadata(request.getOptions())));
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new Failed();
		} catch (IOException error) {
			throw new Failed();
		}
	}

	private record Input(String op, String comfy, List<String> roots, Profile profile, long seed, String prompt, byte[] image) {}

	private record Enhance(String op, int frames, int seconds, int length, int photoLength, Integer areaTop, Profile profile) {}
	record Output(byte[] data, boolean stabilized) {}

	// Never discard a successful diffusion result when the optional second pass is unavailable.
	Output enhance(Request request, byte[] clip, int seconds, byte[] reference, Integer areaTop)
			throws InterruptedException {
		if (installation == null || request.cancelled().get() || seconds < 1 || seconds > 30) return null;
		try {
			return execute(request, clip, seconds, reference, areaTop);
		} catch (Busy | Failed | IOException failed) {
			return null;
		}
	}

	private byte[] execute(Request request) throws IOException, InterruptedException {
		return execute(request, null, 0, null, null).data();
	}

	private Output execute(Request request, byte[] clip, int seconds, byte[] reference, Integer areaTop)
			throws IOException, InterruptedException {
		boolean probe = request == null;
		var cfg = installation;
		Object data;
		if (probe) data = new Input("probe", cfg.comfy(), cfg.roots(), null, 0, null, null);
		else if (clip != null) data = new Enhance("enhance", request.getOptions().profile().frames,
				seconds, clip.length, reference == null ? 0 : reference.length, areaTop, request.getOptions().profile());
		else data = new Input("generate", cfg.comfy(), cfg.roots(), request.getOptions().profile(),
				request.getOptions().seed(), request.getInstructions().prompt(), request.getInstructions().image());
		var engine = new ProcessBuilder(cfg.binary(), "-I", "-B", "-u", cfg.script()).directory(Path.of(cfg.work()).toFile())
				.redirectError(ProcessBuilder.Redirect.DISCARD).start();
		// The two larger passes took 27 and 31 minutes on an 8 GB RTX 2080.
		boolean longTake = data instanceof Input input &&
				(input.profile() == Profile.STAGED_HD_45 || input.profile() == Profile.STAGED_FHD_AREA);
		long timeoutSeconds = probe ? 12 : (longTake ? 2700 : 1800);
		var timeout = Thread.ofVirtual().start(() -> {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
			try {
				while (!engine.waitFor(250, TimeUnit.MILLISECONDS)) {
					if (System.nanoTime() > deadline || !probe && request.cancelled().get()) {
						stop(engine);
						return;
					}
				}
			} catch (InterruptedException done) { Thread.currentThread().interrupt(); }
		});
		try (var input = new BufferedInputStream(engine.getInputStream())) {
			var writer = engine.getOutputStream();
			writer.write(json.writeValueAsBytes(data));
			writer.write('\n');
			if (clip != null) writer.write(clip);
			if (reference != null) writer.write(reference);
			writer.flush();
			if (probe) return new Output(line(input, 8192), false);
			for (int i = 0; i < 10; i++) {
				JsonNode status = json.readTree(line(input, 2048));
				String phase = status.path("phase").asString("");
				if ("BUSY".equals(phase)) throw new Busy();
				if ("CLIP".equals(phase)) {
					int size = status.path("length").asInt(0);
					int frames = clip == null ? request.getOptions().profile().frames : seconds * 24;
					if (size < 1024 || size > 50_000_000 || status.path("frames").asInt(0) != frames)
						throw new Failed();
					byte[] encoded = input.readNBytes(size);
					if (encoded.length != size || request.cancelled().get()) throw new Failed();
					return new Output(encoded, reference != null && status.path("stabilized").asBoolean(false));
				}
				if (!EVENTS.contains(phase)) throw new Failed();
				request.event().accept(phase);
			}
			throw new Failed();
		} finally {
			timeout.interrupt();
			stop(engine);
		}
	}

	private static byte[] line(InputStream source, int limit) throws IOException {
		var row = new ByteArrayOutputStream();
		for (int c; (c = source.read()) >= 0 && row.size() < limit;) {
			if (c == '\n') return row.toByteArray();
			row.write(c);
		}
		throw new Failed();
	}

	private static void stop(Process engine) {
		try {
			engine.getOutputStream().close();
			if (!engine.waitFor(3, TimeUnit.SECONDS)) engine.destroyForcibly();
		} catch (InterruptedException | IOException failure) {
			if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
			engine.destroyForcibly();
		}
	}
}
