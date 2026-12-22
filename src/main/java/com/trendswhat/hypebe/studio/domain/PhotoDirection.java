package com.trendswhat.hypebe.studio.domain;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.trendswhat.hypebe.flow.domain.TravelBrief;

/** Only fixed visual concepts can leave the editor. Neither prompts nor private photos are passed through. */
public record PhotoDirection(ShotLight light, List<String> framing, List<String> details) {
	private record Motif(Pattern pattern, String detail) {
		Motif(String terms, String description) { this(Pattern.compile(terms), description); }
	}

	private static final List<Motif> MOTIFS = List.of(
			new Motif("반영|반사|물에 비친|물비늘|reflect", "natural reflections on the water"),
			new Motif("처마|기와|eaves|roof tiles", "roof tiles and the line of the eaves"),
			new Motif("교각|다리 아래|bridge pier|bridge pillar", "bridge piers seen from the bank"),
			new Motif("누각|정자|pavilion", "the pavilion's authentic timber structure"),
			new Motif("돌담|석벽|성벽|stone wall", "stone masonry and natural wear"),
			new Motif("창살|격자|lattice", "window latticework"),
			new Motif("파도|물결|포말|waves|rippl", "ripples and the water surface"),
			new Motif("백사장|모래사장|바닷가|해변|해안선|shoreline|beach", "shoreline and texture of the sand"),
			new Motif("산책로|산책길|오솔길|보행로|footpath|walkway", "the leading line of the walkway"),
			new Motif("골목|골목길|alley", "the receding alley"),
			new Motif("벚꽃|cherry blossom", "cherry blossom branches"),
			new Motif("단풍|autumn leaves", "autumn foliage"),
			new Motif("숲|나무|forest|trees", "layered foliage and trees"),
			new Motif("능선|산등성이|ridgeline", "overlapping mountain ridges"),
			new Motif("등대|lighthouse", "the lighthouse"),
			new Motif("야간 조명|불빛|점등|가로등|lantern|illuminat", "existing lights at the location"));

	public static PhotoDirection from(Studio.Cut cut) {
		var text = (cut.scene() + " " + cut.motion()).toLowerCase(Locale.ROOT);
		var light = ShotLight.forCut(cut);
		var framing = TravelBrief.cues(text).stream()
				.filter(cue -> {
					var times = TravelBrief.lightSequence(cue);
					return times.isEmpty() || times.contains(light.label());
				})
				.toList();
		var details = MOTIFS.stream().filter(motif -> motif.pattern().matcher(text).find())
				.map(Motif::detail).limit(3).toList();
		return new PhotoDirection(light, framing, details);
	}
}
