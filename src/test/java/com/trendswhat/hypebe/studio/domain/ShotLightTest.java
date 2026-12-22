package com.trendswhat.hypebe.studio.domain;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.StudioDrafts;
import com.trendswhat.hypebe.studio.service.StudioProviders;
import com.trendswhat.hypebe.studio.service.StudioReferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShotLightTest {
	private final Studio.Photo photo = photo("bridge.jpg");
	private final StudioReferences references = mock(StudioReferences.class);
	private final Studio.Selection selection = new Studio.Selection("story", "월정교의 모습", "돌기둥",
			Studio.AudioMode.SILENT, List.of("월정교"));

	private static Studio.Photo photo(String file) {
		return new Studio.Photo("https://upload.wikimedia.org/" + file, null, "Archive", "CC0");
	}

	private static Studio.Cut cut(String title, String scene, String motion) {
		return new Studio.Cut(title, "월정교", scene, motion, null, null, 0, 6, true);
	}

	@Test void timeHintsHaveOneVocabularyInBothLanguagesAndNeverContainRawText() {
		var stages = List.of("새벽", "일출", "아침", "낮", "오후", "일몰", "해질녘", "밤");
		assertEquals(stages, ShotLight.sequence("새벽 → 해돋이 → 아침 → 한낮 → 오후 → 노을 → 해 질 녘 → 야경. 개인 메모"));
		assertEquals(stages, ShotLight.sequence("Dawn, sunrise, morning, daylight, afternoon, sunset, blue_hour, NIGHT"));
		assertEquals(List.of("밤", "아침", "밤"), ShotLight.sequence("야경을 보는 밤, 이튿날 아침, 다시 한밤중"));
		assertEquals(List.of("낮", "밤"), ShotLight.sequence("day to night"));
		assertEquals(List.of("아침", "낮", "오후", "해질녘", "밤"),
				ShotLight.sequence("오전 7시, 오후 12시, 3:00 PM, 18시, 오후 9시"));
		assertEquals(List.of("아침", "밤"), ShotLight.sequence("아침 고요한 강변, 조명이 선명해지는 밤"));
		for (var text : List.of("성산일출봉", "가평 아침고요수목원", "밤나무를 낮은 시점에서 찍고 카메라를 더 낮춰",
				"Seongsan Sunrise Peak", "day trip on a holiday", "knight, nightingale, mourning doves", "편집 8초부터 15초까지, 0:05–0:20", "18시간 일정"))
			assertEquals(List.of(), ShotLight.sequence(text), text);
		for (var light : ShotLight.values()) {
			if (light.specified()) {
				assertSame(light, ShotLight.in(light.label()));
				assertSame(light, ShotLight.in(light.promptCue()));
			}
		}
	}

	@Test void sceneTakesPriorityAndContinuityCannotCrossTwoExplicitTimes() {
		var first = cut("제목", "낮의 돌다리", "pan slowly");
		var next = cut("낮의 기억", "밤하늘 아래", "daylight");
		assertEquals(ShotLight.NIGHT, ShotLight.forCut(next));
		assertEquals(ShotLight.MORNING, ShotLight.forCut(cut("제목", "다리", "Early morning light")));
		assertEquals(ShotLight.SUNSET, ShotLight.forCut(cut("노을", "다리", "static")));
		assertFalse(ShotLight.compatible(first, next));
		assertTrue(ShotLight.compatible(first, cut("낮", "낮의 난간", "slow zoom")));
		var unspecified = cut("다리", "같은 풍경", "slow zoom");
		assertTrue(ShotLight.compatible(first, unspecified));
		assertFalse(ShotLight.compatible(unspecified, next));
		assertTrue(ShotLight.compatible(unspecified, unspecified));
	}

	@Test void lightingScheduleHonorsTopicCardAndPerCutOverridesWithoutLeakingTheNotes() {
		var titleOnly = new Studio.Selection(selection.ideaId(), "월정교 야경", "돌기둥", selection.audioMode());
		assertEquals(List.of("밤"), ShotSchedule.from("월정교", titleOnly).sequence());
		var directed = new Studio.Selection(selection.ideaId(), "월정교 야경", "돌기둥", selection.audioMode(),
				selection.itinerary(), "2컷은 오후, 마지막 장면은 밤. 개인 메모");
		var schedule = ShotSchedule.from("경주 아침부터 밤까지", directed);
		assertEquals(List.of("아침", "낮", "일몰", "밤"), schedule.sequence());
		assertEquals(ShotLight.AFTERNOON, schedule.fallback(1, 4));
		assertEquals(ShotLight.NIGHT, schedule.fallback(3, 4));
		assertFalse(schedule.toString().contains("개인 메모"));
		var onlyLast = ShotSchedule.from("월정교", new Studio.Selection(selection.ideaId(), "다리", "교각",
				selection.audioMode(), selection.itinerary(), "마지막 장면은 야경"));
		assertSame(ShotLight.ANY, onlyLast.fallback(0, 4));
		assertSame(ShotLight.NIGHT, onlyLast.fallback(3, 4));
	}

	@Test void keepsTheOverallDirectionWhenOneCutAlsoHasASpecificTime() {
		var selected = new Studio.Selection(selection.ideaId(), "다리", "교각", selection.audioMode(),
				selection.itinerary(), "아침부터 밤까지, 두 번째 컷은 오후 3시. 메모");
		var schedule = ShotSchedule.from("월정교 야경", selected);
		assertEquals(List.of("아침", "낮", "일몰", "밤"), schedule.sequence());
		assertSame(ShotLight.AFTERNOON, schedule.fallback(1, 4));
		assertSame(ShotLight.SUNSET, schedule.fallback(2, 4));
		assertFalse(schedule.toString().contains("메모"));
	}

	@Test void decodesSmallSamplesAndRejectsMissingCorruptOrContradictoryPhotos(@TempDir Path dir) throws Exception {
		var daytime = picture(dir, "day", 0x72bdff, 0x63a148);
		var night = picture(dir, "night", 0x0c152e, 0x091024);
		var amber = picture(dir, "amber", 0xf09042, 0x593223);
		var dusk = picture(dir, "dusk", 0x3764a5, 0x152134);
		assertTrue(ShotLight.DAY.matches(photo, daytime));
		assertFalse(ShotLight.DAY.matches(photo, night));
		assertFalse(ShotLight.NIGHT.matches(photo, daytime));
		assertTrue(ShotLight.NIGHT.matches(photo, night));
		assertFalse(ShotLight.NIGHT.matches(photo("Bridge_at_noon.jpg"), night));
		assertTrue(ShotLight.SUNSET.matches(photo, amber));
		assertFalse(ShotLight.SUNRISE.matches(photo("Bridge_at_sunset.jpg"), amber));
		assertFalse(ShotLight.SUNSET.matches(photo("Bridge_at_%EC%9D%BC%EC%B6%9C.jpg"), amber));
		assertTrue(ShotLight.DUSK.matches(photo, dusk));
		assertFalse(ShotLight.NIGHT.matches(photo, dir.resolve("missing.jpg")));
		assertFalse(ShotLight.DAY.matches(photo, Files.writeString(dir.resolve("error"), "invalid")));
		assertTrue(ShotLight.ANY.matches(photo, null));
	}

	@Test void checksRealGalleryLightAgainstDayBeachAutumnSunsetAndNight() throws Exception {
		assertTrue(ShotLight.DAY.matches(photo, bundled("126081"))); // Haeundae in deep blue daylight
		assertFalse(ShotLight.DUSK.matches(photo, bundled("126081")));
		assertFalse(ShotLight.SUNSET.matches(photo, bundled("126216"))); // Seokguram autumn foliage
		assertTrue(ShotLight.SUNSET.matches(photo, bundled("128526"))); // Donggung and Wolji
		assertFalse(ShotLight.NIGHT.matches(photo, bundled("2603509"))); // Woljeonggyo daylight
		assertTrue(ShotLight.NIGHT.matches(photo, bundled("970138"))); // Banpo Hangang Park
	}

	private static Path bundled(String id) throws Exception {
		return Path.of(ShotLightTest.class.getResource("/studio/places/" + id + ".jpg").toURI());
	}

	private static Path picture(Path directory, String name, int sky, int ground) throws Exception {
		var image = new BufferedImage(600, 960, BufferedImage.TYPE_INT_RGB);
		var graphics = image.createGraphics();
		try {
			graphics.setColor(new java.awt.Color(sky));
			graphics.fillRect(0, 0, 600, 480);
			graphics.setColor(new java.awt.Color(ground));
			graphics.fillRect(0, 480, 600, 480);
		} finally {
			graphics.dispose();
		}
		var file = directory.resolve(name + ".jpg");
		assertTrue(ImageIO.write(image, "jpg", file.toFile()));
		return file;
	}

	@Test void scheduledScriptDoesNotWaitForDaytimeSnapshotAndFillsMissingLightWithoutAnotherCall() {
		var script = prepare("월정교 아침부터 밤까지", List.of("교각", "난간", "기와", "다리"));
		verifyNoInteractions(references);
		assertEquals(List.of(ShotLight.MORNING, ShotLight.DAY, ShotLight.SUNSET, ShotLight.NIGHT),
				script.cuts().stream().map(ShotLight::forCut).toList());
		assertEquals(30, script.cuts().getLast().endSecond());
		for (var cut : script.cuts()) {
			assertFalse(cut.continuePrevious());
			assertEquals(ShotLight.in(cut.scene()), ShotLight.in(cut.motion()));
			assertNull(cut.photo());
		}
	}

	@Test void explicitTimesCorrectConflictingDraftLightLocallyAndPreserveTheComposition() {
		var script = prepare("월정교 야경, 두 번째 컷은 일몰", List.of("아침의 교각", "한낮의 난간", "오전 7시 전경"),
				"Slow pan along the bridge at 10 AM.");
		verifyNoInteractions(references);
		assertEquals(List.of("밤의 교각", "일몰의 난간", "밤 전경"), script.cuts().stream().map(Studio.Cut::scene).toList());
		assertEquals("Slow pan along the bridge at night.", script.cuts().getFirst().motion());
		assertEquals("A skyline at sunset.", ShotLight.SUNSET.retime("A skyline at morning daylight.", true));
		for (var cut : script.cuts()) {
			assertFalse(cut.continuePrevious());
			assertSame(ShotLight.in(cut.scene()), ShotLight.in(cut.motion()));
		}
	}

	@Test void keepsAnUnevenButCorrectSequenceAndRepairsAnInvertedOneWithoutCallingAgain() {
		var scenes = List.of("아침의 다리", "아침의 강물", "아침의 난간", "일몰의 다리");
		var script = prepare("월정교 아침과 일몰", scenes);
		assertEquals(scenes, script.cuts().stream().map(Studio.Cut::scene).toList());
		var reversed = prepare("월정교 일몰에서 아침으로", scenes);
		assertEquals(List.of(ShotLight.SUNSET, ShotLight.SUNSET, ShotLight.MORNING, ShotLight.MORNING),
				reversed.cuts().stream().map(ShotLight::forCut).toList());
	}

	@Test void anUntimedConnectionCannotCarryAnUncheckedPhotoIntoAnExplicitNightShot() {
		var script = prepare("월정교 마지막 컷은 밤", List.of("난간", "기와", "강물"));
		assertTrue(script.cuts().get(1).continuePrevious());
		assertFalse(script.cuts().getLast().continuePrevious());
		assertSame(ShotLight.NIGHT, ShotLight.forCut(script.cuts().getLast()));
	}

	@Test void daylightReferenceIsNotAssignedToAWriterChosenNightShot(@TempDir Path dir) throws Exception {
		var preview = Files.readAllBytes(picture(dir, "reference", 0x72bdff, 0x63a148));
		when(references.storyboardPhotos(any(), any())).thenReturn(List.of(
				new ScriptGenerator.PhotoInput("월정교", photo, preview)));
		var script = prepare("월정교 풍경", List.of("밤하늘", "낮의 난간", "낮의 지붕"));
		assertNull(script.cuts().getFirst().photo());
		assertFalse(script.cuts().get(1).continuePrevious());
		assertEquals(photo, script.cuts().get(1).photo());
		assertTrue(script.cuts().getLast().continuePrevious());
		assertNull(script.cuts().getLast().photo());
	}

	private Studio.Script prepare(String topic, List<String> scenes) {
		return prepare(topic, scenes, "slow camera");
	}

	private Studio.Script prepare(String topic, List<String> scenes, String motion) {
		var providers = mock(StudioProviders.class);
		var jobs = mock(StudioRepository.class);
		var writer = mock(ScriptGenerator.class);
		var job = new Studio.Job(UUID.randomUUID(), topic, Studio.Status.SCRIPT_PENDING, selection, null,
				List.of(), null, "lease", null, null, null, Studio.LOCAL_OPENAI, null);
		when(providers.script("openai")).thenReturn(writer);
		when(jobs.beginScriptSubmission(job)).thenReturn(true);
		when(jobs.checkpointScript(eq(job), any(), eq("PHOTO_LOOKUP"))).thenReturn(true);
		when(writer.available()).thenReturn(true);
		when(writer.generate(eq(topic), eq(selection), any())).thenAnswer(invocation -> {
			invocation.<Supplier<List<ScriptGenerator.PhotoInput>>>getArgument(2).get();
			var cuts = IntStream.range(0, scenes.size()).mapToObj(index ->
					new Studio.DraftCut("장면", "월정교", scenes.get(index), motion, null, 7, index > 0)).toList();
			return new Studio.Draft("다리", null, cuts);
		});
		var script = StudioDrafts.prepare(job, providers, jobs, references, mock(TravelDestinations.class), "PHOTO_LOOKUP");
		verify(writer).generate(eq(topic), eq(selection), any());
		assertNotNull(script);
		return script;
	}
}
