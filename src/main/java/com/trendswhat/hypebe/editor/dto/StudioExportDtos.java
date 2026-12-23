package com.trendswhat.hypebe.editor.dto;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.ExportSnapshot;
import jakarta.validation.constraints.Min;

public final class StudioExportDtos {
	private StudioExportDtos() {}

	public record ExportRequest(@Min(0) long revision, UUID pictureVersion, @Min(0) Long timelineRevision, Boolean burnCaptions,
			EditorResolution resolution) {}
	public record Export(String id, boolean captions, String version, EditorResolution resolution) {}
	public record Page(List<ExportSnapshot.Entry> items, boolean more) {}
}
