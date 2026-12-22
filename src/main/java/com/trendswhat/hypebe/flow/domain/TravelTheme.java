package com.trendswhat.hypebe.flow.domain;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Match a requested kind of destination against registered place names, not arbitrary city photos. */
public enum TravelTheme {
	FOOD("먹거리 골목", "먹거리|먹을거리|먹자골목|맛골목|음식문화|미식(?:기행|여행|투어|골목|거리|탐방|$)|음식(?:거리|골목|여행|투어)|맛집(?:거리|골목)",
			"먹거리|먹자골목|맛골목|음식문화거리|음식특화거리|(?:족발|대구탕|닭한마리|[쭈주]꾸미|호떡|곱창|막창|닭갈비|떡볶이|순대|국밥|두부|국수|칼국수|냉면|장어구이|회무침|삼치|포차|양꼬치)(?:골목|거리|촌|타운)"),
	CAFE("카페거리", "카페|커피", "(?:카페|커피)(?:거리|골목|마을|길|타운)"),
	MARKET("시장", "전통시장|재래시장|야시장|(?<!전)시장(?:투어|구경|탐방|여행|추천|$)", "시장$|오일장|5일장"),
	SEA("바다", "바다|바닷|파도|해변|해안|해수욕|서핑", "바다|바닷|해변|해수욕장|해안|해상|등대|항구$|(?<!공)항$|호미곶|동백섬|문무대왕릉|청사포|광안대교|섭지코지|용두암"),
	RAIL("기차", "기차|열차|철도|레일바이크|케이티엑스|ktx", "(?<![지묘구권])역$|철도|레일|열차|기차|블루라인파크"),
	FOREST("숲", "숲|산림욕|자연휴양림", "숲|수목원|휴양림|비자림|계림|삼림욕|산림욕"),
	GARDEN("정원", "수목원|식물원|정원(?:산책|여행|투어|$)", "수목원|식물원|정원|후원$"),
	PARK("공원", "공원", "공원"),
	MUSEUM("박물관", "박물관", "박물관"),
	ART("미술관", "미술관", "미술관"),
	TEMPLE("사찰", "사찰|불교|(?<![계명])절(?:에|을|투어|여행)", "(?:사|암)(?:지)?$|사찰|불교|석굴암|대장경"),
	PALACE("궁궐", "궁궐|고궁|궁투어", "궁$|궁과후원|궁궐|궁전"),
	HANOK("한옥", "한옥", "한옥|고택|교촌마을"),
	FALLS("폭포", "폭포", "폭포(?:공원|계곡)?$"),
	LIGHTHOUSE("등대", "등대", "등대"),
	LAKE("호수", "호수", "호수|호$|저수지"),
	CAMP("캠핑장", "캠핑장|글램핑장|야영장", "캠핑장|글램핑장|야영장"),
	ZOO("동물원", "동물원", "동물원|동물공원"),
	AQUARIUM("수족관", "아쿠아리움|수족관", "아쿠아리움|수족관|아쿠아플라넷"),
	VALLEY("계곡", "계곡", "계곡|구곡$"),
	CAVE("동굴", "동굴", "동굴|굴$"),
	HIKING("등산", "등산|산행|하이킹|트레킹", "등산|산$|산국립공원|오름$|둘레길|탐방로|트레킹"),
	RIVER("한강", "한강", "한강"),
	HOT_SPRING("온천", "온천(?:여행|투어|마을|지구|$)", "온천"),
	BEACH("해변", "해변|해수욕장|서핑", "해변|해수욕장|서핑"),
	OBSERVATORY("전망대", "전망대", "전망대|전망타워|타워$"),
	SHOPPING("쇼핑 거리", "쇼핑거리|쇼핑골목", "쇼핑거리|쇼핑골목|패션거리|로데오거리"),
	FESTIVAL("축제", "축제", "축제"),
	SPRING("벚꽃", "벚꽃", "벚꽃|벚나무|왕벚|벚길");

	public final String label;
	private final Pattern requested;
	private final Pattern place;

	TravelTheme(String label, String requested, String place) {
		this.label = label;
		this.requested = Pattern.compile(requested);
		this.place = Pattern.compile(place);
	}

	public boolean matches(String name) {
		return place.matcher(name.replace(" ", "")).find();
	}

	// A matching title alone is ambiguous, e.g. 묘역 is a graveyard, not a railway station.
	public boolean matches(String name, String category) {
		if (category == null || category.isBlank()) return matches(name);
		return switch (this) {
			case SEA -> category.matches("NA020[789]00") || matches(name) && !category.startsWith("VE07");
			case BEACH -> category.equals("NA020900") || matches(name);
			case TEMPLE -> category.equals("HS030100") || name.contains("석굴암");
			case RAIL -> !category.equals("HS010800") && matches(name);
			case FALLS -> category.equals("NA010300") || matches(name);
			case VALLEY -> category.equals("NA010400") || matches(name);
			case CAVE -> category.equals("NA030100");
			case LAKE -> category.equals("NA020200") || name.contains("호수");
			case HIKING -> category.equals("NA010100") || name.contains("둘레길") || name.contains("등산");
			default -> matches(name);
		};
	}

	public static String compact(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
				.replaceAll("[^\\p{L}\\p{N}]", "")
				.replaceAll("(?:맛집|카페|식당|호텔|숙소|쇼핑몰)(?:은|는|을|를)?(?:말고|빼고|제외하고)", "");
	}

	public static List<TravelTheme> requested(String compact) {
		return Arrays.stream(values()).filter(theme -> theme.requested.matcher(compact).find())
				.filter(theme -> theme != SEA || !BEACH.requested.matcher(compact).find()).toList();
	}

	// A restaurant ranking, a booking or a shopping query cannot be established from the tourism directory.
	// A named food or coffee street is a destination in its own right.
	private static final Pattern DINING = Pattern.compile(
			"맛집(?!거리|골목)|맛있는집|맛있는곳|밥집|음식점|식당|레스토랑|술집|횟집|고깃집|고기집|빵집|분식집|국밥집|"
			+ "먹방|먹을곳|먹을만한곳|먹을만한집|뭐먹|메뉴추천|술한잔|브런치|뷔페|주점|포장마차추천|식사추천|음식추천|restaurant|foodreview");
	private static final Pattern VIEW = Pattern.compile("(?:뷰|야경|전망|풍경|노을|일몰|일출|사진|인생샷|포토|경치)맛집");
	private static final Pattern CAFE_SEARCH = Pattern.compile(
			"카페(?!거리|골목|마을|투어|여행|산책|탐방|길)|커피숍|커피전문점|디저트(?:추천|가게|샵|맛집|$)|베이커리|cafe");
	private static final Pattern BUSINESS = Pattern.compile(
			"숙소|호텔|모텔|펜션|팬션|풀빌라|게스트하우스|리조트|숙박|민박|쇼핑(?!거리|골목)|백화점|아울렛|"
			+ "항공권|렌[터트]카|최저가|가격비교|예약방법|실시간날씨|주식시장|증권시장|부동산|중고거래|아파트시세|채용공고|hotel");

	private static final Pattern SEARCH = Pattern.compile("추천|검색|찾아|순위|베스트|평점|목록|리스트|가격|예약|홍보|광고|알려|리뷰");
	static boolean requestsListing(String direction) {
		var text = compact(direction);
		return SEARCH.matcher(text).find() && unsupported(text) != null;
	}

	public static TravelDestination.Issue unsupported(String compact) {
		if (BUSINESS.matcher(compact).find()) return TravelDestination.Issue.BUSINESS;
		if (DINING.matcher(VIEW.matcher(compact).replaceAll("")).find()) return TravelDestination.Issue.DINING;
		if (CAFE_SEARCH.matcher(compact).find()) return TravelDestination.Issue.CAFE;
		return null;
	}
}
