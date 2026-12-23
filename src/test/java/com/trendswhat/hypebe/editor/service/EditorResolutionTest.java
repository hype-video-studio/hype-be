package com.trendswhat.hypebe.editor.service;

import java.awt.Font;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.dto.StudioExportDtos;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.TravelVideoTitles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class EditorResolutionTest {
	@TempDir Path work;

	@Test
	void usesHdForLegacyClientsAndHistory() {
		var json = new ObjectMapper();
		var request = json.readValue("{\"revision\":1}", StudioExportDtos.ExportRequest.class);
		var state = json.readValue("{\"video\":\"old\",\"captions\":false,\"burned\":false}", ExportSnapshot.class);
		assertThat(EditorResolution.orHD(request.resolution())).isEqualTo(EditorResolution.HD);
		assertThat(EditorResolution.orHD(state.resolution())).isEqualTo(EditorResolution.HD);
		var fhd = json.readValue("{\"revision\":1,\"resolution\":\"FHD\"}", StudioExportDtos.ExportRequest.class);
		assertThat(fhd.resolution()).isEqualTo(EditorResolution.FHD);
	}

	@Test
	void scalesBeforeRenderingTheCaptionsAndLeavesFrameNumbersAlone() throws Exception {
		var cues = List.of(new StudioTimeline.Caption(48, 110, "우리의 부산"));
		var font = new Font(Font.SERIF, Font.PLAIN, 24);
		var text = TravelVideoTitles.subtitles(work, font, cues, EditorResolution.FHD);
		assertThat(text).contains("fontsize=45", "h-th-261", "line_spacing=9", "boxborderw=14", "gte(n,48)*lt(n,110)");
		assertThat(Files.readString(work.resolve("subtitle-0.txt"))).isEqualTo("우리의 부산");
		var command = StudioPictureGraph.command(Path.of("source.mp4"), List.of(), List.of(),
				List.of(), Map.of(), x -> null, text, null, EditorResolution.FHD);
		var graph = command.get(command.indexOf("-filter_complex") + 1);
		assertThat(graph).containsSubsequence("setpts=N*512[base0]", "scale=1080:1920", "flags=lanczos",
				"unsharp=", "[scaled]drawtext", "fontsize=45");
		assertThat(command.stream().filter("libx264"::equals)).hasSize(1);
		assertThat(command).containsSubsequence("-crf", "15", "-r", "24", "-video_track_timescale", "12288");
	}

	@Test
	void upscalesEvenWithoutTextAndUsesTheOriginalOutputForHd() {
		for (var resolution : EditorResolution.values()) {
			var command = StudioPictureGraph.command(Path.of("source.mp4"), List.of(), List.of(),
					List.of(), Map.of(), x -> null, "", null, resolution);
			var graph = command.get(command.indexOf("-filter_complex") + 1);
			assertThat(graph.contains("scale=1080:1920")).isEqualTo(resolution == EditorResolution.FHD);
			assertThat(command.get(command.indexOf("-map") + 1))
					.isEqualTo(resolution == EditorResolution.FHD ? "[scaled]" : "[base0]");
		}
	}

	@Test
	void scalesTravelLabelsAndCreditsForTheFinalCanvas() throws Exception {
		var photo = new Studio.Photo("https://example.com/sea.jpg", "https://example.com", "Credit", "CC BY");
		var script = new Studio.Script("부산", null, List.of(
				new Studio.Cut("바다", "광안리", "", "", null, photo, 0, 30, false)));
		var layout = TravelVideoTitles.prepare(work, new Font(Font.SERIF, Font.PLAIN, 24), script,
				List.of(new StudioTimeline.SourceSpan(0, 0, 720)), p -> null, EditorResolution.FHD);
		assertThat(layout.filters()).contains("fontsize=50:x='w-tw-96':y='173+0'", "boxborderw=5:enable='gte(t,27)'");
	}
}
