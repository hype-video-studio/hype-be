package com.trendswhat.hypebe.flow.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/** Match known names in writing order. Contained terms such as 해운대 in 해운대 블루라인파크
 * refer to one shot. A short ambiguous name cannot match inside an unrelated word. */
public final class LocalPlaceNames {
	private LocalPlaceNames() {}

	private record Hit(int start, int end, String label) {}
	private static final Set<String> GENERAL = Set.of("해수욕장", "한옥마을", "박물관", "문화마을", "수목원",
			"해안도로", "미술관", "관광단지", "전망대", "둘레길", "시립박물관", "해변공원", "문화공원", "미디어", "생태공원");

	public static List<String> terms(String prompt) {
		var names = new LinkedHashSet<String>();
		for (var word : prompt.toLowerCase(Locale.ROOT).split("[^가-힣a-z]+")) {
			if (word.length() < 2) continue;
			names.add(word);
			String stem = word.replaceFirst("(?<=..)(에서의|에서|으로|의|부터|까지|처럼|에는|와|과|로|에|를|을|은|는|도|만|강)$", "")
					.replaceFirst("(?<=..)(여행지?|야경|산책|관광|홍보|영상|쇼츠|투어|추천)$", "")
					.replaceFirst("(?<=..)(맛집|식당|먹거리골목|카페거리|커피거리|카페|바다|박물관|미술관|기차|폭포|수목원|사찰|궁궐|한옥|벚꽃)$", "")
					.replaceFirst("(?<=..)(특별자치도|특별시|광역시|시|군|구)$", "");
			names.add(stem);
			if (stem.equals("제주도") || stem.equals("강원도")) names.add(stem.substring(0, 2));
		}
		return List.copyOf(names);
	}

	public static List<String> mentioned(String prompt, List<String> labels, Function<String, String> areaOf) {
		var text = compact(prompt.replaceAll("(?<=[가-힣])(?<!제주)(?<!제주도)우도", "··"));
		var terms = terms(prompt);
		var hits = new ArrayList<Hit>();
		for (String label : labels) {
			String area = areaOf.apply(label);
			for (String alias : aliases(label, area)) {
				if (alias.length() < 2 || alias.equals(area) || GENERAL.contains(alias)) continue;
				if (alias.length() == 2 && !terms.contains(alias) && !terms.contains(area + alias)
						&& !terms.contains(area + "도" + alias)) continue;
				int pos = text.indexOf(alias);
				while (pos != -1) {
					hits.add(new Hit(pos, pos + alias.length(), label));
					pos = text.indexOf(alias, pos + alias.length());
				}
			}
		}
		hits.sort(Comparator.comparingInt(Hit::start).thenComparing(Hit::end, Comparator.reverseOrder()));
		var result = new LinkedHashSet<String>();
		int end = 0;
		for (var hit : hits) {
			if (hit.start() < end) continue;
			result.add(hit.label());
			end = hit.end();
		}
		return List.copyOf(result);
	}

	private static List<String> aliases(String label, String area) {
		var result = new ArrayList<String>();
		var full = compact(label);
		var name = full.split("\\(", 2)[0];
		var local = withoutPrefix(name, area);
		result.add(full);
		if (!name.equals(full)) result.add(name);
		if (!local.equals(name)) result.add(local);
		if (local.endsWith("산국립공원") && local.length() >= 7) result.add(local.substring(0, local.length() - 4));
		if ((local.endsWith("로거리") || local.endsWith("길거리")) && local.length() >= 5)
			result.add(local.substring(0, local.length() - 2));
		if (local.endsWith("해수욕장")) result.add(local.substring(0, local.length() - 4));
		// 안목 on its own usually means judgement, not the beach in Gangneung.
		if (local.endsWith("해변") && local.length() >= 4 && !local.equals("안목해변"))
			result.add(local.substring(0, local.length() - 2));
		// Some names in the tourism directory combine a landmark with an attraction or district.
		String first = label.split(" ", 2)[0];
		if (first.length() >= 3 && first.length() != label.length() && !first.startsWith(area)) result.add(compact(first));
		switch (label) {
			case "해운대 블루라인파크" -> result.add("블루라인파크");
			case "해운대 달맞이길" -> result.add("달맞이길");
			case "해운대 동백섬" -> result.add("동백섬");
			case "흰여울문화마을" -> result.add("흰여울");
			case "경주 대릉원 일원" -> result.add("대릉원");
			case "경주 동궁과 월지" -> result.addAll(List.of("동궁", "월지", "안압지"));
			case "경주 포석정지" -> result.add("포석정");
			case "광화문광장" -> result.add("광화문");
			case "북촌한옥마을 감고당길" -> result.addAll(List.of("북촌", "감고당길"));
			case "창덕궁과 후원" -> result.add("창덕궁");
			case "덕수궁 돌담길" -> result.add("돌담길");
			case "반포한강공원" -> result.add("한강공원");
			case "동대문디자인플라자(DDP)" -> result.add("ddp");
			case "남산공원(서울)" -> result.add("남산");
			case "성산일출봉" -> result.add("일출봉");
			case "산방산유채꽃밭" -> result.add("산방산");
			case "송악산둘레길" -> result.add("송악산");
			case "강릉 오죽헌·시립박물관" -> result.add("오죽헌");
			case "정동진역" -> result.add("정동진");
			case "순천만습지" -> result.add("순천만");
			case "전북 전주 한옥마을" -> result.add("전주한옥마을");
			case "오목대와 이목대" -> result.addAll(List.of("오목대", "이목대"));
			case "한국도로공사 전주수목원" -> result.add("전주수목원");
			default -> {}
		}
		return result;
	}

	private static String withoutPrefix(String name, String area) {
		if (!area.isEmpty() && name.startsWith(area) && name.length() - area.length() >= 3)
			return name.substring(area.length());
		return name;
	}

	private static String compact(String text) {
		return text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
	}
}
