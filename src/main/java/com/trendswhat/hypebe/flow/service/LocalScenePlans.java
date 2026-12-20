package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.trendswhat.hypebe.flow.service.FlowIdeas.*;

/** Scene-based plans for prompts with no usable itinerary. No photo or AI result is implied. */
final class LocalScenePlans {
	private LocalScenePlans() {}

	private static final Pattern TEA = Pattern.compile(
			"녹차|홍차|허브차|보리차|말차|유자차|생강차|밀크티|찻잔|찻잎|다도|티타임|(?:^|\\s)차\\s*(?:한\\s*잔|를?\\s*(?:우리|우려|마시|끓이))");
	private static final Pattern COFFEE = Pattern.compile("커피|핸드\\s*드립|에스프레소|아메리카노|홈카페");
	private static final Pattern RAIN = Pattern.compile("비\\s*(?:오|가\\s*오|내리|가\\s*내리)|빗|장마|소나기");

	private record Approach(String title, String style, String hook, String transition, String reason, List<String> lines) {}
	private record Scene(String label, String view, String motion) {}

	static FlowIdeas plan(String prompt) {
		var tea = TEA.matcher(prompt).find();
		if (tea || COFFEE.matcher(prompt).find()) return drink(prompt, tea);
		var text = prompt.replaceAll("30\\s*초|홍보\\s*영상|만들어\\s*(줘|주세요)", " ").strip().replaceAll("\\s+", " ");
		if (text.isBlank()) text = "오늘의 기록";
		var subject = text.codePointCount(0, text.length()) <= 32 ? text
				: text.substring(0, text.offsetByCodePoints(0, 14)) + "…" + text.substring(text.offsetByCodePoints(text.length(), -16));
		var focus = "‘" + subject + "’";
		return assemble(subject, List.of(
				new Approach(subject + ", 시작부터 끝까지", "시간 순서", "시작 직전, 아직 아무것도 달라지지 않은 순간을 보여 줘요.",
						"준비와 변화, 마지막 모습을 시간순으로 이어요.", "어떻게 달라졌는지 한 번에 볼 수 있어요.",
						List.of("처음의 고요", "조금씩 달라지고", "오늘의 모습이 돼")),
				new Approach(subject + ", 눈에 띄는 세 가지", "세부 관찰", "전체를 먼저 보여 주지 않고 가장 작은 특징으로 시작해요.",
						"모양과 색, 움직임을 차례로 보여 줘요.", "익숙한 대상에서 놓치기 쉬운 특징을 짚어요.",
						List.of("조금 더 가까이", "눈길이 머문 색", "이제야 보이는 것")),
				new Approach(subject + ", 마지막 순간부터", "역순 구성", "가장 인상적인 결과를 먼저 보여 줘요.",
						"처음으로 돌아가 마지막에 같은 장면을 다시 만나요.", "결과를 만든 과정에 호기심을 갖게 해요.",
						List.of("이 순간의 시작", "그때를 떠올리면", "다시 지금으로"))),
				List.of(
						new Scene("시작 전 모습", focus + "의 시작 전 상태가 보이도록 주변을 함께 담아요.", "정면에서 구도를 고정해요."),
						new Scene("첫 변화", "첫 변화가 나타나는 부분에 화면을 채워요.", "바뀌는 부분으로 천천히 다가가요."),
						new Scene("결정적인 순간", "앞 장면과 달라진 점을 옆에서 보여 줘요.", "움직임의 방향을 따라가요."),
						new Scene("마지막 모습", "처음과 같은 구도로 " + focus + "의 마지막 모습을 비교해요.", "첫 화면의 크기로 돌아와 멈춰요."),
						new Scene("작은 특징", focus + "에서 가장 눈에 띄는 모양만 크게 담아요.", "시선을 중앙에 고정해요."),
						new Scene("고유한 색", "주제의 색이 주변과 어떻게 다른지 보여 줘요.", "배경에서 중심으로 초점을 옮겨요."),
						new Scene("움직임의 방향", "작은 부분이 움직이는 순간을 놓치지 않게 담아요.", "낮은 각도에서 수평으로 움직여요."),
						new Scene("한눈에 보기", "앞의 세 부분이 함께 보이도록 " + focus + "의 전체를 보여 줘요.", "천천히 뒤로 물러나요."),
						new Scene("결과 먼저 보기", focus + "의 가장 인상적인 순간을 먼저 담아요.", "첫 화면을 잠깐 멈춰요."),
						new Scene("처음의 단서", "결과를 예고한 첫 단서를 찾아 가까이 담아요.", "비슷한 모양이 겹치는 지점에서 전환해요."),
						new Scene("달라진 과정", "처음과 끝 사이의 변화를 한 장면으로 보여 줘요.", "시선이 향하는 쪽으로 따라가요."),
						new Scene("다시 만난 결과", "첫 화면에서 보이지 않던 주변까지 담아 " + focus + "의 맥락을 보여 줘요.", "조금씩 넓히며 마쳐요.")));
	}

	private static FlowIdeas drink(String prompt, boolean tea) {
		boolean rain = RAIN.matcher(prompt).find();
		var drink = tea ? "차" : "커피";
		var cup = tea ? "찻잔" : "커피잔";
		var material = tea ? "찻잎" : "원두";
		var sound = rain ? "빗소리" : "물소리";
		var setting = rain ? "비 오는 날" : prompt.contains("아침") ? "아침" : "잠시 쉬는 시간";
		return assemble(drink + " 한 잔", List.of(
				new Approach(setting + ", " + drink + " 한 잔이 되기까지", "한 잔의 과정",
						(rain ? "창에 빗방울이 맺히고 " : "창가에 빛이 들고 ") + "빈 " + cup + "이 놓여요.",
						"잔을 준비하고 물을 부은 뒤 첫 모금까지 손의 움직임을 이어요.",
						"준비하는 손과 잔이 변하는 모습을 차례로 담아요.", List.of("창가에 놓인 빈 잔", "천천히 번지는 향", "두 손에 남은 온기")),
				new Approach(sound + "에 섞인 " + drink + " 한 잔", "소리로 잇는 장면",
						"화면이 열리기 전에 " + sound + "부터 들려요.", "주전자의 물줄기와 잔을 내려놓는 소리로 장면을 이어요.",
						"음악을 줄이고 작은 생활 소리에 집중하는 구성입니다.", List.of("조용한 창가", "물방울의 박자", "잔 하나 가만히")),
				new Approach("잠시 멈춘 시간, " + drink + " 한 잔", "쉬어 가는 순간",
						"하던 일을 멈추고 " + cup + "에 손을 뻗어요.", "바쁜 손에서 느려진 호흡으로 시선을 옮겨요.",
						"한 잔을 마시기 전후의 표정과 자세를 대비해요.", List.of("잠시 일을 멈추고", "향을 깊이 들이켜", "한 모금만큼의 쉼"))),
				List.of(
						new Scene(rain ? "빗방울 맺힌 창가" : "창가의 빈 잔", "집 안 창가에 빈 " + cup + "을 놓아요. " + (rain ? "유리를 타고 빗방울이 흘러요." : "잔 옆으로 빛이 들어와요."), "유리창에서 잔 가장자리로 초점을 옮겨요."),
						new Scene(material + " 한 스푼", tea ? "작은 나무 스푼으로 찻잎을 덜어 다관에 넣어요." : "갓 갈아 낸 원두를 종이 필터에 담아요.", "위에서 손끝을 따라 천천히 내려가요."),
						new Scene(tea ? "번지는 찻빛" : "첫 커피 방울", tea ? "따뜻한 물속에 찻잎이 펴지며 맑은 찻빛이 번져요." : "드리퍼 아래로 짙은 커피 방울이 떨어져요.", "투명한 유리 옆에서 색이 짙어지는 순간을 잡아요."),
						new Scene("두 손 안의 " + cup, "두 손으로 " + cup + "을 감싸고 창밖을 보며 첫 모금을 마셔요.", "얼굴 가까이 올라온 잔에서 천천히 멀어져요."),
						new Scene(rain ? "창을 두드리는 비" : "물이 끓는 주전자", rain ? "빗방울이 창을 두드리고 식탁에는 " + cup + "이 보여요." : "주전자 안쪽에서 작은 기포가 올라와요.", "소리가 들리는 쪽으로 짧게 시선을 돌려요."),
						new Scene("주전자의 물줄기", "주전자 끝에서 가느다란 물줄기가 " + (tea ? "다관 안으로" : "드리퍼로") + " 흘러요.", "물줄기를 따라 위에서 아래로 내려가요."),
						new Scene("받침에 닿는 " + cup, cup + "을 받침에 놓자 맑은 소리가 나요.", "잔의 밑면과 받침이 닿는 순간에 멈춰요."),
						new Scene("잔에 남은 잔물결", cup + "에 남은 동그란 물결이 잦아들어요.", "잔 위에서 수면을 내려다보며 끝내요."),
						new Scene("잠시 덮어 둔 책", "읽던 페이지에 책갈피를 꽂고 " + cup + " 옆에 책을 내려놓아요.", "책의 글자에서 잔 쪽으로 이동해요."),
						new Scene(cup + "을 드는 손", "손잡이에 손가락을 걸어 조심스럽게 잔을 들어요.", "탁자 높이에서 잔을 따라 올라가요."),
						new Scene(drink + " 향을 맡는 순간", "얼굴 가까이 " + cup + "을 가져와 눈을 감고 향을 맡아요.", "입가와 코끝을 옆에서 부드럽게 담아요."),
						new Scene(rain ? "비 내리는 창 너머" : "다시 펼친 책", rain ? "잔을 내려놓고 빗물이 흐르는 창을 바라봐요." : "가벼운 표정으로 책을 다시 펼쳐요.", "어깨 너머로 여백을 남기고 화면을 고정해요.")));
	}

	private static FlowIdeas assemble(String topic, List<Approach> approaches, List<Scene> scenes) {
		var shots = new LinkedHashMap<String, Shot>();
		for (var scene : scenes) shots.put(scene.label(), new Shot(scene.view(), scene.motion()));
		var choices = List.copyOf(shots.keySet());
		var ideas = new ArrayList<Idea>();
		for (int i = 0; i < approaches.size(); i++) {
			var plan = approaches.get(i);
			var treatment = new Treatment(plan.style(), plan.transition(), plan.reason(), choices, Map.of(), true, shots);
			ideas.add(new Idea(Kind.values()[i], topic, plan.title(), plan.hook(),
					new Lyrics(plan.title(), "잔잔한 연주곡", plan.lines()), choices.subList(i * 4, i * 4 + 4), treatment));
		}
		return new FlowIdeas(ideas);
	}
}
