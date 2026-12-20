package com.trendswhat.hypebe.flow.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
			"축제", "전시", "행사", "공연", "야경", "일출", "일몰", "노을", "아침", "밤", "당일치기", "가족", "어린이", "커플",
			"산책", "드라이브", "등산", "서핑", "캠핑", "기차", "맛집", "카페", "전통시장", "역사", "문화", "체험", "한옥",
			"바다", "산책로", "단풍", "벚꽃", "골목", "박물관", "미술관", "숲", "해안", "바닷길", "조용한", "감성", "활기찬");
	private static final Pattern DATES = Pattern.compile("(?<!\\d)(?:20[0-9]{2}\\s*년|(?:1[0-2]|[1-9])\\s*월|[1-9]\\s*박\\s*\\d{1,2}\\s*일)");
	private record Cue(String label, Pattern pattern) {
		Cue(String label, String expression) { this(label, Pattern.compile(expression)); }
	}
	private static final List<Cue> CUES = List.of(
			new Cue("첫 장면", "첫|시작|오프닝|opening"), new Cue("두 번째 장면", "두번째|2번|2컷|2장면"),
			new Cue("세 번째 장면", "세번째|3번|3컷|3장면"), new Cue("마지막 장면", "마지막|엔딩|마무리|ending"),
			new Cue("넓은 전경", "넓게|전경|광각|와이드|wide"), new Cue("가까운 디테일", "가까이|디테일|접사|클로즈업|closeup|detail"),
			new Cue("천천히", "천천히|느리게|여유롭게|slow"), new Cue("빠르게", "빠르게|경쾌하게|brisk|fast"),
			new Cue("확대", "확대|줌인|다가|zoomin|pushin"), new Cue("축소", "축소|줌아웃|멀어|zoomout|pullback"),
			new Cue("고정 구도", "고정|멈춰|static|locked"), new Cue("수평 이동", "가로로|좌우|패닝|horizontal|pan(?:left|right)"),
			new Cue("눈높이", "눈높이|eyelevel"), new Cue("항공 시점", "항공|드론|aerial"),
			new Cue("따뜻한 색감", "따뜻|따스|warm"), new Cue("차분한 분위기", "차분|고요|잔잔|calm"),
			new Cue("해 질 무렵", "석양|노을|일몰|sunset"), new Cue("야경", "야경|밤|night"),
			new Cue("일출", "해돋이|일출|sunrise"));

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
				destination.themes().stream().map(theme -> theme.label), THEMES.stream().filter(text::contains))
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
		return CUES.stream().filter(c -> c.pattern().matcher(compact).find()).map(Cue::label).limit(8).toList();
	}
}
