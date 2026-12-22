package com.trendswhat.hypebe.studio.domain;

import java.util.Map;

public final class MusicPresets {
	private MusicPresets() {}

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
	public record Style(int bpm, String description) {}

	public static boolean supports(String style) {
		return style != null && STYLES.containsKey(style);
	}

	public static Style find(String name) { return STYLES.get(name); }

	// The CLI only receives an installed preset. A script or edited caption cannot become a model prompt.
	public static Studio.Script withPreset(Studio.Script script, Studio.Selection selection) {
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
}
