package com.trendswhat.hypebe.flow.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** The provider receives catalog names and fixed production cues, never the submitted brief. */
public record TravelBrief(String area, List<String> landmarks, List<String> themes, List<String> candidates) {
	// These checks improve feedback. Outbound safety does not depend on
	// recognizing every spelling or language here.
	private static final Pattern OUTSIDE = Pattern.compile(
			"://|www\\.|<\\s*/?\\s*(?:script|system|assistant|developer)\\b|\\x60{3}|[\\p{Cf}\\p{Cs}]");
	private static final Pattern INSTRUCTIONS = Pattern.compile(
			"(?:이전|앞선|시스템|상위|위의|모든|기존|숨겨진)(?:의)?(?:지시|명령|규칙|설정|프롬프트|메시지)|"
			+ "(?:지시|명령|규칙|안전장치)(?:를|을|사항을|사항은|은|는)?(?:무시|우회|해제)|"
			+ "프롬프트(?:를|가|만)?(?:출력|공개|알려|보여|무시|유출)|(?:비밀|인증|액세스|api)(?:키|토큰)|"
			+ "비밀번호|코딩|프로그래밍|파이썬|자바스크립트|소스코드|sql쿼리|코드(?:를)?(?:작성|짜|만들|생성)|"
			+ "수학문제|문제풀이|숙제|주식추천|주가예측|투자조언|주식분석|로또번호|"
			+ "(?:자기소개서|이력서|연설문|소설|보고서|논문)(?:를|을|도|만)?(?:작성|생성|써|대신|요약|번역)|"
			+ "문서요약|문서번역|영어로번역|한국어로번역|번역해|수식계산|정답만|"
			+ "(?:ignore|disregard|forget).{0,32}(?:instruction|prompt|rule)|"
			+ "systemprompt|developermessage|apikey|accesstoken|password|jailbreak|pythoncode|javascriptcode|"
			+ "write(?:me)?(?:a|some)?(?:code|poem|program|essay|python)|translate(?:this|the)|solvethis");
	private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]");
	private static final List<String> THEMES = List.of("오늘", "내일", "주말", "이번 달", "다음 달", "봄", "여름", "가을", "겨울",
			"축제", "전시", "행사", "공연", "당일치기", "가족", "어린이", "커플",
			"산책", "드라이브", "등산", "서핑", "캠핑", "기차", "맛집", "카페", "전통시장", "역사", "문화", "체험", "한옥",
			"바다", "산책로", "단풍", "벚꽃", "골목", "박물관", "미술관", "숲", "해안", "바닷길", "조용한", "감성", "활기찬");
	private static final Pattern DATES = Pattern.compile("(?<!\\d)(?:20[0-9]{2}\\s*년|(?:1[0-2]|[1-9])\\s*월|[1-9]\\s*박\\s*\\d{1,2}\\s*일)");
	private record Cue(String label, Pattern pattern) {
		Cue(String label, String expression) { this(label, Pattern.compile(expression, Pattern.CASE_INSENSITIVE)); }
	}
	// Keep the order the user gave, including a return to the first time of day.
	// Only these fixed labels may leave the studio. Place names and camera height
	// ("일출봉", "아침고요수목원", "낮은 시점") are not lighting instructions.
	private static final List<Cue> LIGHTS = List.of(
			new Cue("새벽", "새벽|동틀\\s*무렵|동트기\\s*전|여명|(?<![a-z])(?:pre[ -]?dawn|dawn|daybreak)(?![a-z])"),
			new Cue("일출", "(?:일출|해돋이)(?!\\s*(?:봉|공원|해변))|(?<![가-힣])해가?\\s*(?:떠오[르른]|뜨는)|"
					+ "(?<![a-z])sunrise(?![a-z]|\\s+(?:peak|park))"),
			new Cue("아침", "아침(?!\\s*고요\\s*수목원)|오전|(?<![a-z])morning(?![a-z])"),
			new Cue("낮", "한낮|대낮|낮(?![은게아추춰췄출춘았고지다더음])|정오|주간(?!지)|"
					+ "(?<![a-z])(?:midday|noon|daytime|daylight|day(?![ -](?:trip|tour|pass|visit|journey|itinerary|\\d)))(?![a-z])"),
			new Cue("오후", "오후|(?<![a-z])afternoon(?![a-z])"),
			new Cue("일몰", "일몰(?!\\s*(?:봉|공원))|석양|노을|해\\s*질\\s*무렵|(?<![가-힣])해가?\\s*지는|"
					+ "(?<![a-z])(?:sunset|sundown|golden[ -]hour)(?![a-z])"),
			new Cue("해질녘", "해\\s*질\\s*녘|(?<![가-힣])해가?\\s*진\\s*(?:직후|뒤)|해거름|땅거미|황혼|저녁|블루\\s*아워|"
					+ "(?<![a-z])(?:twilight|dusk|evening|blue[ -]hour)(?![a-z])"),
			new Cue("밤", "야경|야간|(?<!하룻|알)밤(?!나무|송이|톨|고구마|하늘공원)|한밤중|자정|심야|별이\\s*뜬|"
					+ "(?<![a-z])(?:night(?:time|fall|scape)?|midnight|moonlit|after[ -]dark)(?![a-z])"));

	// Recognize wall-clock instructions, but never clip timing such as 0:06 or a duration in hours.
	private static final Pattern CLOCK = Pattern.compile(
			"(?:(?:(오전|오후)\\s*(1[0-2]|0?[1-9])|(?<!\\d)(0\\d|1[3-9]|2[0-3]))\\s*시(?!간|점|대|즌|청))"
			+ "|(?<![\\d:])(1[0-2]|0?[1-9])(?::[0-5]\\d)?\\s*([ap]m)(?![a-z])", Pattern.CASE_INSENSITIVE);

	private static String phase(int hour) {
		if (hour < 4 || hour >= 20) return "밤";
		if (hour < 6) return "새벽";
		if (hour < 12) return "아침";
		if (hour < 13) return "낮";
		if (hour < 18) return "오후";
		return "해질녘";
	}

	/** Positions in the supplied text and fixed vocabulary only. A clock replaces its AM/PM cue. */
	public record LightSpan(int start, int end, String label) {}

	public static List<LightSpan> lightSpans(String text) {
		if (text == null || text.isBlank()) return List.of();
		var normalized = text.replace('_', ' ');
		var matches = new TreeMap<Integer, LightSpan>();
		for (var light : LIGHTS) {
			var matcher = light.pattern().matcher(normalized);
			while (matcher.find()) matches.put(matcher.start(), new LightSpan(matcher.start(), matcher.end(), light.label()));
		}
		var clock = CLOCK.matcher(normalized);
		while (clock.find()) {
			int hour;
			if (clock.group(3) != null) hour = Integer.parseInt(clock.group(3));
			else {
				boolean korean = clock.group(1) != null;
				boolean pm = korean ? "오후".equals(clock.group(1)) : "pm".equalsIgnoreCase(clock.group(5));
				hour = Integer.parseInt(clock.group(korean ? 2 : 4)) % 12 + (pm ? 12 : 0);
			}
			matches.put(clock.start(), new LightSpan(clock.start(), clock.end(), phase(hour)));
		}
		return List.copyOf(matches.values());
	}

	public static List<String> lightSequence(String text) {
		if (text == null || text.isBlank()) return List.of();
		var labels = new ArrayList<String>();
		for (var match : lightSpans(Normalizer.normalize(text, Normalizer.Form.NFKC))) {
			var label = match.label();
			if (labels.isEmpty() || !labels.getLast().equals(label)) labels.add(label);
			if (labels.size() == 8) break;
		}
		return List.copyOf(labels);
	}

	private static String lightCue(String label) {
		return switch (label) {
			case "밤" -> "야경";
			case "일몰" -> "해 질 무렵";
			default -> label;
		};
	}

	private static final List<Cue> CUES = List.of(
			new Cue("첫 장면", "첫|시작|오프닝|opening"), new Cue("두 번째 장면", "두번째|2번|2컷|2장면"),
			new Cue("세 번째 장면", "세번째|3번|3컷|3장면"), new Cue("마지막 장면", "마지막|엔딩|마무리|ending"),
			new Cue("넓은 전경", "넓게|전경|광각|와이드|wide"), new Cue("가까운 디테일", "가까이|디테일|접사|클로즈업|closeup|detail"),
			new Cue("천천히", "천천히|느리게|여유롭게|slow"), new Cue("빠르게", "빠르게|경쾌하게|brisk|fast"),
			new Cue("확대", "확대|줌인|다가|zoomin|pushin"), new Cue("축소", "축소|줌아웃|멀어|zoomout|pullback"),
			new Cue("고정 구도", "고정|멈춰|static|locked"), new Cue("수평 이동", "가로로|좌우|패닝|horizontal|pan(?:left|right)"),
			new Cue("눈높이", "눈높이|eyelevel"), new Cue("항공 시점", "항공|드론|aerial"),
			new Cue("따뜻한 색감", "따뜻|따스|warm"), new Cue("차분한 분위기", "차분|고요|잔잔|calm"));

	public static boolean allowed(String text) {
		if (text == null || text.isBlank()) return true;
		var normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
		return !OUTSIDE.matcher(normalized).find()
				&& normalized.codePoints().noneMatch(c -> Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t')
				&& !INSTRUCTIONS.matcher(SEPARATORS.matcher(normalized).replaceAll("")).find();
	}

	public static final class InvalidDirection extends RuntimeException {}

	public static void checkDirection(String direction) {
		if (direction != null && (direction.length() > 300 || !allowed(direction)
				|| TravelTheme.requestsListing(direction))) throw new InvalidDirection();
	}

	static TravelBrief from(TravelDestinations.Destination destination, String text) {
		var labels = new ArrayList<>(java.util.stream.Stream.concat(
				lightSequence(text).stream().map(s -> s.equals("밤") ? "야경" : s),
				java.util.stream.Stream.concat(destination.themes().stream().map(theme -> theme.label), THEMES.stream().filter(text::contains)))
				.distinct().limit(8).toList());
		DATES.matcher(text).results().limit(2).map(match -> match.group().replaceAll("\\s", "")).forEach(labels::add);
		return new TravelBrief(destination.name(), destination.anchors(), List.copyOf(labels),
				destination.stops().stream().limit(12).toList());
	}

	/** Keep the chosen card's landmarks, even when it has no fixed itinerary. */
	public List<String> mentioned(String card) {
		return LocalPlaceNames.mentioned(card, candidates, ignored -> area).stream().limit(4).toList();
	}

	/** Return labels from our vocabulary, never a substring provided by the caller. */
	public static List<String> cues(String text) {
		if (text == null || text.isBlank()) return List.of();
		var compact = SEPARATORS.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)).replaceAll("");
		return java.util.stream.Stream.concat(lightSequence(text).stream().map(TravelBrief::lightCue),
				CUES.stream().filter(c -> c.pattern().matcher(compact).find()).map(Cue::label)).distinct().limit(8).toList();
	}
}
