package com.trendswhat.hypebe.editor.dto;

import java.util.List;

import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;

public final class EditorDtos {
	private EditorDtos() {}

	public record Preview(String id) {}
	public record AudioView(StudioAudio.Arrangement arrangement, List<StudioAudio.Media> media) {}
	public record TimelineView(List<StudioTimeline.SourceCut> sourceCuts, StudioTimeline.Arrangement original,
			StudioTimeline.Arrangement arrangement) {}
}
