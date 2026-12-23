package com.trendswhat.hypebe.studio.dto;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.trendswhat.hypebe.studio.domain.Studio.Asset;
import com.trendswhat.hypebe.studio.domain.Studio.AssetStatus;
import com.trendswhat.hypebe.studio.domain.Studio.Job;
import com.trendswhat.hypebe.studio.domain.Studio.RedoPlan;
import com.trendswhat.hypebe.studio.domain.Studio.Script;
import com.trendswhat.hypebe.studio.domain.Studio.Segment;
import com.trendswhat.hypebe.studio.domain.Studio.Selection;
import com.trendswhat.hypebe.studio.domain.Studio.Status;
import com.trendswhat.hypebe.studio.domain.Studio.Version;
import com.trendswhat.hypebe.studio.domain.Studio.VideoPlan;

public final class StudioDtos {
	private StudioDtos() {}

	public record Submission(View view, boolean pending) {}

	public record Creation(boolean openAiScript, boolean instrumental, boolean vocal, String scriptSource) {}

	public record View(String prompt, Status status, Selection selection, Script script, String scriptRevision,
			String videoRevision, boolean scriptEditable, VideoPlan videoPlan,
			int readyAssets, int totalAssets, boolean uploadedAudio, boolean audioRecoverable, String errorCode,
			Renders renders, boolean localPhotoVideo, boolean localMode, boolean canCopyStoryboard, boolean canGenerateShots, String generationRevision,
			@JsonInclude(JsonInclude.Include.NON_NULL) Creation creation, boolean production) {
		public static View from(Job job, VideoPlan plan, String revision, Renders renders, boolean localPhotoVideo,
				boolean localMode, Creation creation) {
			boolean shots = localMode && job.canGenerateShots();
			return new View(job.prompt(), job.status(), job.selection(), job.script(), job.scriptRevision(), revision,
					job.scriptEditable(), plan, (int) job.assets().stream().filter(asset -> asset.status() == AssetStatus.READY).count(),
					job.assets().size(), job.audioUpload() != null, job.audioRecoverable(), job.errorCode(), renders,
					localPhotoVideo, localMode, localMode && job.canCopyStoryboard(), shots, shots ? job.generationRevision() : null,
					creation, "promo".equals(job.scriptProvider()));
		}
	}

	public record Renders(UUID published, UUID attempt, List<Integer> replacedSegments,
			List<VersionView> versions, RedoPlan plan) {}

	public record VersionView(UUID id, boolean legacy, List<Segment> segments, List<Integer> replacedSegments) {
		public static VersionView from(Version version) {
			return new VersionView(version.id(), version.legacy(), version.assets().stream().map(Asset::segment)
					.filter(java.util.Objects::nonNull).toList(), version.replacedSegments());
		}
	}
}
