package com.trendswhat.hypebe.generation.domain;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class WanDevice {
	private WanDevice() {}

	public enum Profile {
		COMPACT(49, "Wan 2.1"), DETAIL(65, "Wan 2.1"), CINEMA(81, "Wan 2.2"), STAGED(65, "Wan 2.2"),
		STAGED_HD(29, "Wan 2.2 · 720p"), STAGED_HD_45(45, "Wan 2.2 · 720p 45장"),
		STAGED_FHD_AREA(49, "Wan 2.2 · FHD 부분 동작");
		public final int frames;
		public final String model;
		Profile(int frames, String model) {
			this.frames = frames;
			this.model = model;
		}
	}

	/** MiB thresholds from the runner. Only profiles(), never these hints, authorizes a request. */
	public record Requirements(int memory, int ram, int free, int available, int commit, int loadBelow) {
		public static Map<Profile, Requirements> read(JsonNode limits) {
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
	public record Machine(String gpu, int memory, int free, int ram, int available, int load, List<Profile> profiles,
			List<Profile> installedProfiles, String problem, boolean enhancement, boolean cameraLock, boolean motionArea,
			Integer commit, Map<Profile, Requirements> requirements) {
		public static Machine absent(String code) {
			return new Machine("", 0, 0, 0, 0, -1, List.of(), List.of(), code, false, false, false, null, Map.of());
		}

		public static Machine fromProbe(ObjectMapper json, JsonNode state) {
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
}
