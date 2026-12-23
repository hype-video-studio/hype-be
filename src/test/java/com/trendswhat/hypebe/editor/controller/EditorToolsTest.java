package com.trendswhat.hypebe.editor.controller;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.service.AuthService;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.repository.EditRequestUsage;
import com.trendswhat.hypebe.editor.service.EditAssistant;
import com.trendswhat.hypebe.editor.service.EditorAccess;
import com.trendswhat.hypebe.editor.service.StudioPictureGraph;
import com.trendswhat.hypebe.production.repository.ProductionRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import com.trendswhat.hypebe.studio.service.StudioLocationSound;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EditorToolsTest {
	private static final List<StudioTimeline.SourceCut> CUTS = List.of(
			new StudioTimeline.SourceCut("첫 컷", "처음", 0, 180),
			new StudioTimeline.SourceCut("둘째", "다음", 180, 360),
			new StudioTimeline.SourceCut("끝", "마지막", 360, 720));

	private StudioTimeline.Clip clip(int index, int start, int end, Integer frames) {
		return new StudioTimeline.Clip(UUID.randomUUID(), index, start, end, null, null, frames, null);
	}

	@Test
	void onlyDeclaredEditsCanShortenTheMovieAndNeverDuplicateTheSource() {
		var clips = List.of(clip(0, 0, 120, null), clip(2, 360, 720, 180));
		assertTrue(StudioTimeline.validClips(clips, 3, 300));
		assertFalse(StudioTimeline.validClips(clips, 3));
		assertFalse(StudioTimeline.validClips(clips, 3, 301));
		assertFalse(StudioTimeline.validClips(List.of(clips.getFirst(), clip(0, 110, 210, 100)), 3, 220));
		assertFalse(StudioTimeline.validClips(List.of(clip(2, 360, 721, 361)), 3, 361));
		assertFalse(StudioTimeline.validClips(List.of(clip(0, 0, 180, 721)), 3, 721));
		assertFalse(StudioTimeline.validClips(List.of(clip(0, 0, 180, 30)), 3, 30));
		assertFalse(StudioTimeline.isSourceOrder(clips));
		assertTrue(StudioTimeline.needsRender(clips));
	}

	@Test
	void mapsCaptionAndAudioBoundariesUsingTheSamePlaybackClock() {
		var clips = List.of(clip(2, 360, 720, 1440), clip(0, 0, 360, 180));
		var edit = new StudioTimeline.Arrangement(4, clips, List.of(new StudioTimeline.Marker(1500, "여기")),
				null, null, true, 1620, StudioTimeline.Canvas.SQUARE);
		var saved = StudioTimeline.normalize(edit, 3).withRevision(5);
		assertEquals(1620, saved.frames());
		assertEquals(StudioTimeline.Canvas.SQUARE, saved.aspect());
		assertEquals(List.of(new StudioTimeline.Caption(0, 1440, "마지막"),
				new StudioTimeline.Caption(1440, 1530, "처음"), new StudioTimeline.Caption(1530, 1620, "다음")),
				StudioTimeline.captionCues(saved, CUTS));
		assertTrue(StudioTimeline.captions(StudioTimeline.captionCues(saved, CUTS)).contains("00:01:00.000 --> 00:01:03.750"));
		var sound = StudioLocationSound.filter(clips);
		assertTrue(sound.contains("atempo=0.5,atempo=0.5,apad,atrim=end_sample=2880000"));
		assertTrue(sound.contains("atempo=2.0,apad,atrim=end_sample=360000"));
	}

	@Test
	void aShorterEditRejectsOutOfRangeLayersAndMarkers() {
		var clips = List.of(clip(1, 200, 300, null));
		var layer = new StudioVisual.Placement(UUID.randomUUID(), UUID.randomUUID(), StudioVisual.Layer.OVERLAY, 40, 0, 61);
		assertThrows(IllegalArgumentException.class, () -> StudioTimeline.normalize(
				new StudioTimeline.Arrangement(0, clips, List.of(), List.of(), List.of(layer), true, 100, null), 3));
		assertThrows(IllegalArgumentException.class, () -> StudioTimeline.normalize(
				new StudioTimeline.Arrangement(0, clips, List.of(new StudioTimeline.Marker(101, "x")), null, null, true, 100, null), 3));
		assertThrows(IllegalArgumentException.class, () -> StudioTimeline.normalize(
				new StudioTimeline.Arrangement(0, clips, List.of(), List.of(new StudioTimeline.Caption(40, 101, "x")),
						null, true, 100, null), 3));
	}

	@Test
	void preservesStyleAndCanvasAndProducesAnExplicitRenderGraph() {
		var look = new StudioTimeline.Look(5, 110, 125, 10, true, StudioTimeline.Mosaic.LEFT);
		var clip = new StudioTimeline.Clip(UUID.randomUUID(), 0, 0, 180, 0, 6, 90, look);
		var style = new StudioTimeline.CaptionStyle("#FFDE36", 40, StudioTimeline.Position.CENTER,
				StudioTimeline.Typeface.BOLD, false);
		var edit = new StudioTimeline.Arrangement(0, List.of(clip), List.of(),
				List.of(new StudioTimeline.Caption(0, 90, " 안녕 ", style)), null, true, 90, StudioTimeline.Canvas.LANDSCAPE);
		var normalized = StudioTimeline.normalize(edit, CUTS.size());
		assertEquals(style, normalized.captions().getFirst().style());
		assertEquals("안녕", normalized.captions().getFirst().text());
		var json = JsonMapper.builder().build();
		assertEquals(normalized, json.readValue(json.writeValueAsBytes(normalized), StudioTimeline.Arrangement.class));
		var cmd = StudioPictureGraph.command(Path.of("movie.mp4"), StudioPictureGraph.ranges(edit.clips()),
				edit.clips(), List.of(), Map.of(), ignored -> null, "", null, EditorResolution.FHD,
				EditorResolution.HD, edit.aspect());
		var graph = cmd.get(cmd.indexOf("-filter_complex") + 1);
		for (String part : List.of("deshake=", "eq=brightness=0.05", "saturation=1.25", "colorbalance=", "trim=end_frame=90",
				"pixelize=", "fade=t=out:s=83:n=6", "crop=1920:1080", "atempo=2.0")) assertTrue(graph.contains(part), part);
	}

	@Test
	void validatesLanguageVoiceTextSizeAndIsolatedRequests() {
		var good = new EditorToolController.Line(15, 24, "안녕하세요");
		var request = new EditorToolController.Request(List.of(good), null, "en", "F2");
		assertTrue(request.valid(true));
		assertTrue(request.valid(false));
		assertFalse(new EditorToolController.Request(List.of(good,good), null, "en", null).valid(false));
		assertFalse(new EditorToolController.Request(List.of(good), null, null, "F1").valid(false));
		assertFalse(new EditorToolController.Request(List.of(new EditorToolController.Line(0, 1, "a".repeat(1601))),
				null, null, "F1").valid(true));
		try (var factory = Validation.buildDefaultValidatorFactory()) {
			var invalid = new EditorToolController.Request(List.of(good), "any", "x", "../voice");
			assertEquals(3, factory.getValidator().validate(invalid).size());
			var style = new StudioTimeline.CaptionStyle("not-a-color", 120, null, null, null);
			assertEquals(2, factory.getValidator().validate(new StudioTimeline.Caption(0, 10, "말", style)).size());
		}
	}

	@Test
	void deniesUnownedOrUnfinishedProjectsBeforeTakingCapacity() {
		var jobs = mock(StudioRepository.class);
		var users = mock(AuthService.class);
		var slots = mock(StudioTranscodeSlots.class);
		var controller = new EditorToolController(new EditorAccess(mock(ProductionRepository.class), jobs, mock(EditRequestUsage.class)), users, slots, JsonMapper.builder().build());
		var flow = UUID.randomUUID();
		when(users.userId(argThat(principal -> "owner".equals(principal.getName())))).thenReturn(40L);
		var project = mock(Studio.Job.class);
		when(project.status()).thenReturn(Studio.Status.SCRIPT_PENDING);
		when(jobs.find(flow, 40L)).thenReturn(Optional.of(project));
		assertEquals(DomainException.Reason.MISSING, assertThrows(DomainException.class,
				() -> controller.options(flow, () -> "other", null)).reason());
		assertEquals(DomainException.Reason.CONFLICT, assertThrows(DomainException.class,
				() -> controller.options(flow, () -> "owner", null)).reason());
		verifyNoInteractions(slots);
	}

	@Test
	void optionalSuggestionsCannotExceedTheActualEdit() {
		var input = new EditAssistant.Input("자막", 725, List.of(new EditAssistant.Cut(900, "여행")),
				List.of(), true, true, null, 900);
		assertTrue(input.valid());
		assertTrue(new EditAssistant.Action(EditAssistant.Kind.MARKER, 725, 726, null, "x").valid(input));
		assertFalse(new EditAssistant.Action(EditAssistant.Kind.CAPTIONS, 0, 720, 1, null).valid(input));
		assertFalse(new EditAssistant.Action(EditAssistant.Kind.MARKER, 900, 901, null, "x").valid(input));
	}
}
