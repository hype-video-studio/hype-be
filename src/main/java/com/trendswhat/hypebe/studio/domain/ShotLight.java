package com.trendswhat.hypebe.studio.domain;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

import com.trendswhat.hypebe.flow.domain.TravelBrief;

/** Lighting belongs to a shot, independently of the seconds it occupies on the timeline. */
public enum ShotLight {
	ANY("", "Keep the available natural light at the location."),
	DAWN("새벽", "Soft cool dawn light and a faint glow just above the horizon."),
	SUNRISE("일출", "At sunrise, first low warm sunlight, cool shadows and a brightening sky."),
	MORNING("아침", "Natural morning daylight, soft fresh light with gentle directional shadows."),
	DAY("낮", "In full daylight, with a bright sky and natural midday shadows."),
	AFTERNOON("오후", "In afternoon daylight, sun still well above the horizon and directional shadows."),
	SUNSET("일몰", "During sunset, low amber sunlight, a warm horizon and long shadows."),
	DUSK("해질녘", "At twilight, fading blue sky after sunset and the first lights coming on."),
	NIGHT("밤", "After nightfall, dark sky, believable practical lights and restrained reflections.");

	private final String label;
	private final String prompt;

	ShotLight(String label, String prompt) {
		this.label = label;
		this.prompt = prompt;
	}

	public String label() { return label; }
	public String promptCue() { return prompt; }
	public boolean specified() { return this != ANY; }

	static List<String> sequence(String text) {
		return TravelBrief.lightSequence(text);
	}

	static ShotLight fromLabel(String label) {
		for (var light : values()) if (light.label.equals(label)) return light;
		return ANY;
	}

	public static ShotLight in(String text) {
		var labels = sequence(text);
		return labels.isEmpty() ? ANY : fromLabel(labels.getFirst());
	}

	public static ShotLight forCut(Studio.Cut cut) {
		// The editable visual description takes precedence over a generic motion or subtitle.
		var light = in(cut.scene());
		if (!light.specified()) light = in(cut.motion());
		return light.specified() ? light : in(cut.title());
	}

	/** Correct a conflicting time in the writer's draft locally, retaining the shot and camera movement. */
	public String retime(String draft, boolean english) {
		var text = Normalizer.normalize(draft, Normalizer.Form.NFKC);
		var replacement = english ? (this == DAY ? "daylight" : name().toLowerCase(Locale.ROOT)) : label;
		var result = new StringBuilder();
		int end = 0;
		for (var span : TravelBrief.lightSpans(text)) {
			if (span.start() < end) continue;
			// "Morning daylight" describes one phase, even though both words are recognised.
			if (end == 0 || !text.substring(end, span.start()).isBlank()) {
				result.append(text, end, span.start()).append(replacement);
			}
			end = span.end();
		}
		return result.append(text, end, text.length()).toString();
	}

	public boolean canContinueFrom(ShotLight previous) {
		// An untimed continuation can inherit the previous shot. A newly specified
		// light needs its own checked source if the previous light is unknown.
		return !specified() || this == previous;
	}

	static boolean compatible(Studio.Cut previous, Studio.Cut next) {
		return forCut(next).canContinueFrom(forCut(previous));
	}

	public boolean matches(Studio.Photo photo, Path file) {
		if (!specified()) return true;
		try {
			if (file == null || !Files.isRegularFile(file) || Files.size(file) > Studio.MAX_PHOTO_BYTES) return false;
			try (var input = new FileImageInputStream(file.toFile())) {
				return matches(photo, input);
			}
		} catch (IOException | RuntimeException invalid) {
			return false;
		}
	}

	public boolean matchesReference(ScriptGenerator.PhotoInput photo) {
		if (!specified()) return true;
		if (photo.jpeg() == null || photo.jpeg().length > Studio.MAX_PHOTO_BYTES) return false;
		try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(photo.jpeg()))) {
			return matches(photo.photo(), input);
		} catch (IOException | RuntimeException invalid) {
			return false;
		}
	}

	private boolean matches(Studio.Photo photo, ImageInputStream input) throws IOException {
		var hint = filenameLight(photo.url());
		if (hint == ANY) hint = filenameLight(photo.sourceUrl());
		// A sunset and a sunrise can have identical colours. Never contradict a descriptive file name.
		if (hint.specified() && hint != this) return false;
		var pixels = sample(input);
		if (pixels == null) return false;
		return switch (this) {
			case ANY -> true;
			case NIGHT -> pixels.night();
			case DAWN, DUSK -> pixels.twilight() || (hint == this && !pixels.daylight());
			case SUNRISE, SUNSET -> pixels.goldenHorizon() || (hint == this && !pixels.night());
			case MORNING, DAY, AFTERNOON -> pixels.daylight();
		};
	}

	private static ShotLight filenameLight(String url) {
		if (url == null || url.isBlank()) return ANY;
		var path = url.split("[?#]", 2)[0];
		var file = URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
		var labels = sequence(file);
		return labels.size() == 1 ? fromLabel(labels.getFirst()) : ANY;
	}

	/** A small decoded sample checks broad visual compatibility, not the exact capture hour. */
	private static Exposure sample(ImageInputStream input) throws IOException {
		var readers = ImageIO.getImageReaders(input);
		if (!readers.hasNext()) return null;
		var reader = readers.next();
		try {
			if (!"JPEG".equalsIgnoreCase(reader.getFormatName()) && !"PNG".equalsIgnoreCase(reader.getFormatName())) return null;
			reader.setInput(input, true, true);
			int width = reader.getWidth(0), height = reader.getHeight(0);
			if (width <= 0 || height <= 0 || (long) width * height > 24_000_000) return null;
			int step = Math.max(1, (Math.max(width, height) + 79) / 80);
			var params = reader.getDefaultReadParam();
			params.setSourceSubsampling(step, step, 0, 0);
			var image = reader.read(0, params);
			int count = image.getWidth() * image.getHeight();
			int top = Math.max(1, image.getHeight() / 2) * image.getWidth();
			int light = 0, sky = 0, dark = 0, warm = 0, blue = 0, bright = 0, previous = 0;
			for (int p = 0; p < count; p++) {
				int rgb = image.getRGB(p % image.getWidth(), p / image.getWidth());
				int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
				int y = (54 * r + 183 * g + 19 * b) >> 8;
				light += y;
				if (y < 65) dark++;
				if (y > 160) bright++;
				if (p < top) {
					sky += y;
					// Broad warm sky, not scattered red leaves or painted roof tiles.
					if (r > 150 && r > g + 22 && r > b + 34 && g > 65
							&& p % image.getWidth() != 0 && Math.abs(y - previous) < 13) warm++;
					previous = y;
					if (b > r + 20 && b > g + 10 && y > 35 && y < 145) blue++;
				}
			}
			return new Exposure((double) light / count, (double) sky / top, (double) dark / count,
					(double) bright / count, (double) warm / top, (double) blue / top);
		} finally {
			reader.dispose();
		}
	}

	private record Exposure(double mean, double sky, double dark, double bright, double warm, double blue) {
		boolean night() { return mean < 80 && sky < 94 && dark >= 0.5 && bright < 0.16 && blue < 0.4; }
		boolean twilight() { return mean < 100 && sky >= 48 && sky < 154 && (blue >= 0.18 || warm >= 0.1) && bright < 0.28 && !night(); }
		boolean goldenHorizon() { return warm >= 0.1 && sky >= 80 && sky >= mean && !night(); }
		boolean daylight() { return mean >= 90 && sky >= 75 && dark < 0.52 && !twilight() && !goldenHorizon(); }
	}
}
