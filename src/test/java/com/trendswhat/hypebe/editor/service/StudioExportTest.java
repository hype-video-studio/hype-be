package com.trendswhat.hypebe.editor.service;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StudioExportTest {
	@Test
	void sidecarKeepsTheOriginalVideoAndSeparatesCaptionVersionsWithoutAnotherEncode() throws Exception {
		var files = new StudioFiles();
		var flow = UUID.randomUUID();
		var picture = files.editorExport(flow, "example");
		var folder = Files.createDirectories(picture.getParent());
		try {
			Files.writeString(picture, "test data");
			var captions = List.of(new StudioTimeline.Caption(0, 48, "한강의 새벽"));
			var first = EditorExport.bindCaptions(files, flow, "example", captions, false);
			assertTrue(Files.isSameFile(picture, files.editorExport(flow, first)));
			assertEquals(first, EditorExport.bindCaptions(files, flow, "example", captions, false));
			var second = EditorExport.bindCaptions(files, flow, "example", List.of(new StudioTimeline.Caption(0, 72, "다시 서울")), false);
			assertNotEquals(first, second);
			assertTrue(Files.readString(files.editorCaptionFile(flow, second)).contains("다시 서울"));
			assertEquals(StudioTimeline.captions(captions), Files.readString(files.editorCaptionFile(flow, first)));
		} finally {
			MediaProcess.clear(folder);
		}
	}

	@Test
	void onlyCopiesProjectSourcesAndEditableMedia() {
		for (var name : List.of("video.mp4", "video-1.mp4", "editor-visual-1.jpg", "editor-audio-1.wav", "reference-1.jpg"))
			assertTrue(StudioFiles.projectAsset(name), name);
		for (var name : List.of("editor-scenes-v1-cache.txt", "editor-picture-v1.mp4", "editor-audio-1.wav.waveform-v1",
				"editor-caption-hash.vtt", "editor-mix-hash.mp4", ".staging", "example.tmp"))
			assertFalse(StudioFiles.projectAsset(name), name);
	}
}
