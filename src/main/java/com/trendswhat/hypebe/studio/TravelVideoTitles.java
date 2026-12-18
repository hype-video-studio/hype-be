package com.trendswhat.hypebe.studio;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.IntStream;

import javax.imageio.ImageIO;

final class TravelVideoTitles {
	static final String FONT_FILE = "titles-font.ttc";
	private static final int OPENING_END_FRAME = 36;
	private static final int ENDING_SECONDS = 3;
	private static final int MAX_LINE_WIDTH = 588;
	private static final String CENTER = "(w-tw)/2";
	private static final String RIGHT = "w-tw-64";
	private static final FontRenderContext FONT_CONTEXT = new FontRenderContext(null, true, true);
	private enum TextStyle {
		LIGHT(":fontcolor=0xfaf7ed:borderw=2:bordercolor=black@0.78"),
		DARK(":fontcolor=0x171611:borderw=1:bordercolor=0xfaf7ed@0.45"),
		CREDIT(":fontcolor=0xfaf7ed:box=1:boxcolor=black@0.68:boxborderw=3"),
		CAPTION(":fontcolor=white:box=1:boxcolor=black@0.72:boxborderw=9:line_spacing=6");

		private final String filter;

		TextStyle(String filter) { this.filter = filter; }
	}

	private final Path work;
	private final Font font;
	private final StringBuilder filters = new StringBuilder();
	private int nextFile;

	private TravelVideoTitles(Path work, Font font) {
		this.work = work;
		this.font = font;
	}

	record Layout(String filters, String metadata) {}

	static Layout prepare(Path work, Font font, Studio.Script script, Function<Studio.Photo, Path> picture) throws IOException {
		var spans = IntStream.range(0, script.cuts().size()).mapToObj(index -> {
			var cut = script.cuts().get(index);
			return new StudioTimeline.SourceSpan(index, cut.startSecond() * StudioAudio.FRAMES_PER_SECOND,
					cut.endSecond() * StudioAudio.FRAMES_PER_SECOND);
		}).toList();
		return prepare(work, font, script, spans, picture);
	}

	static Layout prepare(Path work, Font font, Studio.Script script, List<StudioTimeline.SourceSpan> spans,
			Function<Studio.Photo, Path> picture) throws IOException {
		return new TravelVideoTitles(work, font).layout(script, spans, picture);
	}

	static String subtitles(Path work, Font font, List<StudioTimeline.Caption> cues) throws IOException {
		var layout = new TravelVideoTitles(work, font);
		for (var cue : cues) {
			var text = cue.text().lines().flatMap(line -> layout.lines(line, 30).stream())
					.collect(java.util.stream.Collectors.joining("\n"));
			layout.appendText(text, 30, CENTER, "min(h*0.79-th/2,h-th-174)",
					frames(cue.startFrame(), cue.endFrame()), TextStyle.CAPTION);
		}
		return layout.filters.substring(1);
	}

	private Layout layout(Studio.Script script, List<StudioTimeline.SourceSpan> spans,
			Function<Studio.Photo, Path> picture) throws IOException {
		var credits = new LinkedHashSet<String>();
		var metadata = new LinkedHashSet<String>();
		var styles = new HashMap<Integer, TextStyle>();
		for (var span : spans) {
			var cut = script.cuts().get(span.cutIndex());
			var timing = frames(span.startFrame(), span.endFrame());
			var photo = cut.photo();
			var style = styles.computeIfAbsent(span.cutIndex(), ignored ->
					photo != null && brightBehindLabel(picture.apply(photo)) ? TextStyle.DARK : TextStyle.LIGHT);
			int y = appendLines(lines(cut.place(), 33), 33, RIGHT, "115", timing, style);
			appendLines(lines(cut.placeEnglish(), 24), 24, RIGHT, Integer.toString(115 + y), timing, style);
			if (photo == null) continue;
			var attribution = String.join(" / ", photo.credit(), photo.license());
			if (photo.origin() == null) credits.add(attribution);
			metadata.add(cut.place() + " / " + attribution + " / AI 영상화"
					+ (photo.sourceUrl() == null ? "" : " " + photo.sourceUrl() + " " + photo.url())
					+ (photo.licenseUrl() == null ? "" : " " + photo.licenseUrl()));
		}

		var ending = "gte(t," + (Studio.TOTAL_SECONDS - ENDING_SECONDS) + ")";
		var titleTiming = "lt(n," + OPENING_END_FRAME + ")+" + ending;
		var destination = script.destination();
		var titleText = normalized(destination == null ? script.title() : destination.name());
		int titleSize = titleSize(titleText);
		var title = lines(titleText, titleSize);
		var english = lines(destination == null ? null : Objects.toString(destination.english(), "").toUpperCase(Locale.ROOT), 25);
		int height = title.size() * (titleSize + 8) + english.size() * 33;
		int y = appendLines(title, titleSize, CENTER, "(h-" + height + ")/2", titleTiming, TextStyle.LIGHT);
		appendLines(english, 25, CENTER, "(h-" + height + ")/2+" + y, titleTiming, TextStyle.LIGHT);

		if (!credits.isEmpty()) {
			var endingLines = new ArrayList<>(List.of("사진 출처 · AI 영상화"));
			for (var credit : credits) endingLines.addAll(lines(credit, 20));
			appendLines(endingLines, 20, RIGHT, "h-" + (62 + endingLines.size() * 28), ending, TextStyle.CREDIT);
		}
		return new Layout(filters.toString(), String.join(" | ", metadata));
	}

	private int appendLines(List<String> lines, int size, String x, String y, String timing, TextStyle style) throws IOException {
		int offset = 0;
		for (var line : lines) {
			appendText(line, size, x, y + "+" + offset, timing, style);
			offset += size + 8;
		}
		return offset;
	}

	private void appendText(String text, int size, String x, String y, String timing, TextStyle style) throws IOException {
		var file = (style == TextStyle.CAPTION ? "subtitle-" : "title-") + nextFile++ + ".txt";
		Files.writeString(work.resolve(file), text);
		filters.append(",drawtext=fontfile=").append(FONT_FILE).append(":textfile=").append(file)
				.append(":expansion=none:fontsize=").append(size)
				.append(":x='").append(x).append("':y='").append(y).append('\'')
				.append(style.filter).append(":enable='").append(timing).append('\'');
	}

	private static String frames(int start, int end) {
		return "gte(n," + start + ")*lt(n," + end + ")";
	}

	private static boolean brightBehindLabel(Path path) {
		if (path == null || !Files.isRegularFile(path)) return false;
		try {
			var image = ImageIO.read(path.toFile());
			if (image == null) return false;
			// Sample the subtitle region of the same centered 9:16 crop used for references.
			int width = Math.min(image.getWidth(), image.getHeight() * 9 / 16);
			int height = Math.min(image.getHeight(), image.getWidth() * 16 / 9);
			int left = (image.getWidth() - width) / 2;
			int top = (image.getHeight() - height) / 2;
			int bright = 0;
			for (int row = 9; row <= 16; row++) {
				for (int column = 50; column <= 90; column += 5) {
					int rgb = image.getRGB(left + width * column / 100, top + height * row / 100);
					int luma = 2126 * (rgb >> 16 & 255) + 7152 * (rgb >> 8 & 255) + 722 * (rgb & 255);
					if (luma >= 1_750_000) bright++;
				}
			}
			return bright >= 48;
		} catch (IOException ex) {
			return false;
		}
	}

	private static String normalized(String value) {
		return Objects.toString(value, "").replaceAll("[\\p{Z}\\s\\p{Cc}]+", " ").strip();
	}

	private int titleSize(String text) {
		var large = font.deriveFont(60.0f);
		double widest = java.util.Arrays.stream(text.split(" "))
				.mapToDouble(word -> large.getStringBounds(word, FONT_CONTEXT).getWidth()).max().orElse(0);
		return Math.clamp((int) Math.floor(60 * MAX_LINE_WIDTH / Math.max(widest, MAX_LINE_WIDTH)), 26, 60);
	}

	private List<String> lines(String value, int size) {
		var text = normalized(value);
		if (text.isEmpty()) return List.of();
		var attributed = new AttributedString(text);
		attributed.addAttribute(TextAttribute.FONT, font.deriveFont((float) size));
		var measurer = new LineBreakMeasurer(attributed.getIterator(), FONT_CONTEXT);
		var lines = new ArrayList<String>();
		while (measurer.getPosition() < text.length()) {
			int start = measurer.getPosition();
			measurer.nextLayout(MAX_LINE_WIDTH);
			int end = measurer.getPosition();
			if (end < text.length() && text.charAt(end) != ' ' && text.charAt(end - 1) != ' ') {
				int boundary = text.lastIndexOf(' ', end - 1);
				if (boundary > start) {
					end = boundary;
					measurer.setPosition(boundary + 1);
				}
			}
			if (end < text.length() && text.charAt(end) == ' ') measurer.setPosition(end + 1);
			var line = text.substring(start, end).strip();
			if (!line.isEmpty()) lines.add(line);
		}
		return lines;
	}
}
