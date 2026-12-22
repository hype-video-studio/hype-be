package com.trendswhat.hypebe.editor.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.trendswhat.hypebe.studio.domain.Studio;

import static com.trendswhat.hypebe.editor.domain.StudioTimeline.*;

/** The two generation prompts have independent clocks. Only the editor sees their shot boundaries. */
public final class ProductionScenes {
	private ProductionScenes() {}

	private static final String TIME = "((?:0{1,2}:){0,2}\\d{1,2}(?:[.,]\\d{1,3})?)";
	private static final String UNIT = "\\h*(?:초|(?:seconds?|secs?|s)(?![a-z]))?";
	private static final Pattern RANGE = Pattern.compile("(?<![\\d./])(?<!\\d:)" + TIME + UNIT
			+ "\\h*(?:[-–—−~〜～→]|부터|에서|to)\\h*" + TIME + "(?!\\d|[.,:]\\d)" + UNIT + "(?:까지)?",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern EDGE = Pattern.compile("^[\\s\\[\\]():：|·*•,;/-]+|[\\s\\[(*|,;/-]+$");

	private record Span(int start, int end, int label, int text) {}

	public static List<SourceCut> read(Studio.Script script) {
		if (!Boolean.FALSE.equals(script.titleCaptions()) || script.cuts().size() != 2) return List.of();
		var shots = new ArrayList<SourceCut>();
		for (int i = 0; i < 2; i++) {
			var cut = script.cuts().get(i);
			if (cut.photo() != null || cut.startSecond() != i * 15 || cut.endSecond() != (i + 1) * 15) return List.of();
			var parts = parse(cut, i);
			if (parts.isEmpty()) {
				shots.add(new SourceCut(cut.title(), "", cut.startSecond() * FRAMES_PER_SECOND,
						cut.endSecond() * FRAMES_PER_SECOND, false, i, cut.scene()));
			} else shots.addAll(parts);
		}
		return shots.size() > 2 && shots.size() <= MAX_CLIPS ? List.copyOf(shots) : List.of();
	}

	private static int frames(String time) {
		var seconds = time.substring(time.lastIndexOf(':') + 1).replace(',', '.');
		return (int) Math.round(Double.parseDouble(seconds) * FRAMES_PER_SECOND);
	}

	private static List<SourceCut> parse(Studio.Cut cut, int index) {
		var prompt = cut.scene();
		if (prompt == null || prompt.isBlank()) return List.of();
		int first = cut.startSecond() * FRAMES_PER_SECOND;
		int length = (cut.endSecond() - cut.startSecond()) * FRAMES_PER_SECOND;
		var matcher = RANGE.matcher(prompt);
		var spans = new ArrayList<Span>();
		var marked = new ArrayList<Span>();
		while (matcher.find()) {
			int start = frames(matcher.group(1)), end = frames(matcher.group(2));
			if (end <= start || end - start >= length || end > first + length) continue;
			var span = new Span(start, end, matcher.start(), matcher.end());
			spans.add(span);
			if (prompt.substring(0, span.label()).stripTrailing().endsWith("[")
					&& prompt.substring(span.text()).stripLeading().startsWith("]")) marked.add(span);
		}
		// A timed line of dialogue inside a labelled shot is part of its description.
		if (marked.size() >= 2) spans = marked;
		// Never infer cuts from isolated sound cues, overlapping time ranges or an incomplete clock.
		if (spans.size() < 2) return List.of();
		int origin = spans.getFirst().start();
		if ((origin != 0 && origin != first) || spans.getLast().end() != origin + length) return List.of();
		var result = new ArrayList<SourceCut>();
		for (int i = 0; i < spans.size(); i++) {
			var span = spans.get(i);
			if (i > 0 && spans.get(i - 1).end() != span.start()) return List.of();
			int stop = i + 1 < spans.size() ? spans.get(i + 1).label() : prompt.length();
			var scene = EDGE.matcher(prompt.substring(span.text(), stop)).replaceAll("");
			var title = scene.split("[:：\\n.!?。]", 2)[0].strip();
			if (title.isBlank()) title = cut.title() + " " + (i + 1);
			if (title.codePointCount(0, title.length()) > 32) title = title.substring(0, title.offsetByCodePoints(0, 31)) + "…";
			result.add(new SourceCut(title, "", first + span.start() - origin, first + span.end() - origin, false, index, scene));
		}
		return result;
	}
}
