package com.trendswhat.hypebe.studio.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.service.EditorPictureRenderer;
import com.trendswhat.hypebe.editor.service.StudioPictureGraph;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.trendswhat.hypebe.editor.domain.EditorResolution.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalMasterTest {
	@TempDir Path dir;

	@Test void looksUpOnlyTheMasterForThesePreviewBytes() throws Exception {
		var preview = Files.writeString(dir.resolve("video.mp4"), "approved preview");
		var master = Files.writeString(StudioFiles.localMaster(preview), "approved master");
		assertTrue(StudioFiles.projectAsset(master.getFileName().toString()));
		assertFalse(StudioFiles.projectAsset(".motion-source-fhd.mp4"));
		var duplicate = Files.copy(preview, dir.resolve("video-revision.mp4"));
		assertEquals(master, StudioFiles.localMaster(duplicate));
		Files.writeString(preview, "updated");
		assertNotEquals(master, StudioFiles.localMaster(preview));
	}

	@Test void passesTheOriginalFullSizePicturesAndTheirClockThroughUnchanged() throws Exception {
		var flow = UUID.randomUUID();
		var preview = Files.writeString(dir.resolve("video.mp4"), "preview");
		var master = Files.writeString(StudioFiles.localMaster(preview), "master");
		var files = new StudioFiles() {
			@Override public Path video(UUID id, UUID version) { return preview; }
		};
		var cut = new Studio.Cut("여름", "부산", "", "", null, null, 0, 30, false);
		var video = new Studio.Version(null, true, null, new Studio.Script("부산", null, List.of(cut)), List.of(), null, List.of());
		var timeline = StudioTimeline.original(video.sourceCuts());
		assertEquals(master, EditorPictureRenderer.render(files, flow, video, timeline, Map.of(), List.of(), FHD));
		assertEquals(preview, EditorPictureRenderer.render(files, flow, video, timeline, Map.of(), List.of(), HD));
	}

	@Test void composesReplacementsAndCreditsWithoutDownsamplingTheMaster() {
		var photos = new LocalMovie.Shot(dir.resolve("photo.jpg"), false, 22, "바다");
		var movie = new LocalMovie.Shot(dir.resolve("shot.mp4"), true, 8, "부산");
		for (var args : List.of(LocalMovie.arguments(List.of(photos, movie), null, FHD),
				LocalMovie.replaceShots(List.of(photos, movie), dir.resolve("previous.mp4"), FHD))) {
			var filters = args.get(args.indexOf("-filter_complex") + 1);
			assertTrue(filters.contains("scale=1080:1920"));
			assertFalse(filters.contains("scale=720:1280"));
			assertTrue(filters.contains("fontsize=24"));
			assertTrue(filters.contains("boxborderw=9:x=45:y=h-105"));
			assertTrue(args.contains("26M"));
		}
	}

	@Test void keepsEveryLayerOnTheFullCanvasAfterReordering() {
		var asset = new StudioVisual.Asset(UUID.randomUUID(), "sample.png", StudioVisual.Kind.PHOTO, 720);
		var overlay = new StudioVisual.Placement(UUID.randomUUID(), asset.id(), StudioVisual.Layer.OVERLAY,
				152, 0, 48, StudioVisual.Corner.BOTTOM_RIGHT, StudioVisual.Size.MEDIUM);
		var replace = new StudioVisual.Placement(UUID.randomUUID(), asset.id(), StudioVisual.Layer.REPLACEMENT, 24, 0, 30);
		var batch = List.of(new StudioPictureGraph.Range(96, 720, 0, 2), new StudioPictureGraph.Range(0, 96, 1, 0));
		var args = StudioPictureGraph.command(dir.resolve("master.mp4"), batch, List.of(), List.of(replace, overlay),
				Map.of(asset.id(), asset), a -> dir.resolve(a.name()), "drawtext=textfile=c.txt", null, FHD, FHD);
		var filters = args.get(args.indexOf("-filter_complex") + 1);
		assertTrue(filters.contains("pad=1080:1920"));
		assertTrue(filters.contains("min(390/iw,540/ih)"));
		assertTrue(filters.contains("overlay=x=main_w-overlay_w-36:y=main_h-overlay_h-519"));
		assertTrue(filters.contains("[base2]drawtext=textfile=c.txt[picture]"));
		assertFalse(filters.contains("unsharp"));
		assertTrue(StudioPictureGraph.partial(dir.resolve("master.mp4"), batch, "part.mp4", FHD).contains("26M"));
	}
}
