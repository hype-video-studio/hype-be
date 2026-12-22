package com.trendswhat.hypebe.studio.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Only server-defined lighting labels and shot positions are sent to the writer. */
public record ShotSchedule(List<String> sequence, Map<String, String> byCut) {
	private static final Pattern CUT = Pattern.compile(
			"첫(?:\\s*번째)?\\s*(?:컷|장면|씬)|처음|오프닝|두\\s*번째|둘째|세\\s*번째|셋째|네\\s*번째|넷째|"
					+ "마지막|엔딩|(?<!\\d)[1-8]\\s*(?:번(?:째)?|컷|장면|씬)|(?:컷|장면|씬)\\s*[1-8](?!\\d)");
	private static final Pattern ARC = Pattern.compile("부터.*까지|에서.*까지|from .* to ", Pattern.CASE_INSENSITIVE);

	public static ShotSchedule from(String topic, Studio.Selection selected) {
		var times = parse(topic);
		if (!times.timed()) times = parse(selected.title() + " " + selected.hook());
		if (selected.direction() == null) return times;
		var instructions = parse(selected.direction());
		if (instructions.byCut().isEmpty()) return instructions.timed() ? instructions : times;
		var overrides = new LinkedHashMap<>(times.byCut());
		overrides.putAll(instructions.byCut());
		var sequence = instructions.sequence().isEmpty() ? times.sequence() : instructions.sequence();
		return new ShotSchedule(sequence, Map.copyOf(overrides));
	}

	private static ShotSchedule parse(String text) {
		var positions = CUT.matcher(text).results().toList();
		var byCut = new LinkedHashMap<String, String>();
		for (int i = 0; i < positions.size(); i++) {
			var position = positions.get(i);
			int end = i + 1 < positions.size() ? positions.get(i + 1).start() : text.length();
			var lights = ShotLight.sequence(text.substring(position.end(), end));
			if (lights.size() != 1) continue;
			var which = switch (position.group().charAt(0)) {
				case '첫', '처', '오' -> "1";
				case '두', '둘' -> "2";
				case '세', '셋' -> "3";
				case '네', '넷' -> "4";
				case '마', '엔' -> "last";
				default -> position.group().replaceAll("[^1-8]", "");
			};
			byCut.put(which, lights.getFirst());
		}
		var stages = ShotLight.sequence(byCut.isEmpty() ? text : text.substring(0, positions.getFirst().start()));
		// A requested day-long transition should not jump straight from breakfast to night.
		if (stages.size() == 2 && stages.getLast().equals("밤") && ARC.matcher(text).find()) {
			var first = ShotLight.fromLabel(stages.getFirst());
			if (first == ShotLight.DAWN || first == ShotLight.SUNRISE || first == ShotLight.MORNING)
				stages = List.of(first.label(), "낮", "일몰", "밤");
			else if (first == ShotLight.DAY || first == ShotLight.AFTERNOON)
				stages = List.of(first.label(), "일몰", "밤");
		}
		return new ShotSchedule(stages, Map.copyOf(byCut));
	}

	public boolean timed() { return !sequence.isEmpty() || !byCut.isEmpty(); }

	/** A compliant draft can linger on a phase, e.g. three morning shots followed by one sunset. */
	public ShotSchedule withDraftTiming(List<Studio.DraftCut> cuts) {
		if (sequence.size() < 2 || !byCut.isEmpty()) return this;
		var phases = new ArrayList<String>();
		var timing = new ArrayList<String>();
		for (var cut : cuts) {
			var light = ShotLight.in(cut.scene() + " " + cut.motion());
			if (!light.specified()) return this;
			if (timing.isEmpty() || !timing.getLast().equals(light.label())) phases.add(light.label());
			timing.add(light.label());
		}
		return phases.equals(sequence) ? new ShotSchedule(List.copyOf(timing), byCut) : this;
	}

	/** Per-cut instructions take priority over the overall time progression. */
	public ShotLight fallback(int index, int count) {
		String light = byCut.get(Integer.toString(index + 1));
		if (light == null && index == count - 1) light = byCut.get("last");
		if (light != null) return ShotLight.fromLabel(light);
		if (sequence.isEmpty()) return ShotLight.ANY;
		int stage = Math.round((float) index * (sequence.size() - 1) / Math.max(1, count - 1));
		return ShotLight.fromLabel(sequence.get(stage));
	}
}
