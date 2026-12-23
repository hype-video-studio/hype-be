package com.trendswhat.hypebe.editor.domain;

import java.util.UUID;

public record ExportSnapshot(String video, UUID picture, StudioTimeline.Arrangement timeline, StudioAudio.Arrangement audio,
			boolean captions, boolean burned, String credits, EditorResolution resolution) {
	public record Entry(String id, String video, long savedAt, int shots, int music, boolean captions, boolean burned,
			EditorResolution resolution) {}
}
