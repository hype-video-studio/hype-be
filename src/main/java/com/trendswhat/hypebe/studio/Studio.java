package com.trendswhat.hypebe.studio;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;

final class Studio {
	static final int TOTAL_SECONDS = 30;
	static final int MIN_CUTS = 3;
	static final int MAX_CUTS = 8;

	enum Status { SCRIPT_PENDING, SCRIPT_FAILED, REVIEW, VIDEO_PENDING, VIDEO_FAILED, VIDEO_UNCERTAIN, COMPLETE }

	enum IdeaKind { story, education, trend }

	enum AudioMode { SILENT, INSTRUMENTAL, VOCAL }

	record Selection(
			@NotNull IdeaKind kind,
			@NotBlank @Size(max = 160) String title,
			@NotBlank @Size(max = 500) String hook,
			@NotNull AudioMode audioMode) {}

	record Draft(String title, String musicStyle, List<DraftCut> cuts) {}

	record DraftCut(String title, String place, String scene, String motion, String lyric, Integer seconds, Boolean continuePrevious) {}

	record ScriptEdit(@NotBlank String revision, @NotBlank @Size(max = 100) String title,
			@Size(max = 180) String musicStyle,
			@NotNull @Size(min = MIN_CUTS, max = MAX_CUTS) List<@NotNull @Valid CutEdit> cuts) {}

	record CutEdit(@NotBlank @Size(max = 60) String title, @NotBlank @Size(max = 100) String place,
			@NotBlank @Size(max = 350) String scene, @NotBlank @Size(max = 550) String motion,
			@Size(max = 100) String lyric, Boolean continuePrevious) {}

	record Photo(String url, String sourceUrl, String credit, String license) {}

	record Cut(String title, String place, String scene, String motion, String lyric, Photo photo,
			int startSecond, int endSecond, boolean continuePrevious) {
		Cut withPhoto(Photo source) {
			return new Cut(title, place, scene, motion, lyric, source, startSecond, endSecond, continuePrevious);
		}
	}

	record Shot(int cutIndex, int startSecond, int endSecond) {}

	record Segment(int startSecond, int endSecond, int renderSeconds, List<Shot> shots) {
		int seconds() { return endSecond - startSecond; }
	}

	record Script(String title, String musicStyle, List<Cut> cuts) {}

	record VideoPlan(List<Segment> segments, List<AssetStatus> segmentStatuses, int readySegments,
			Integer maximumSeconds, Integer maximumReferences) {}

	record View(String prompt, Status status, Selection selection, Script script, String scriptRevision,
			boolean scriptEditable, VideoPlan videoPlan,
			int readyAssets, int totalAssets, boolean uploadedAudio, String errorCode) {}

	enum AssetStatus { WAITING, SUBMITTING, SUBMITTED, READY }

	record Asset(String provider, AssetStatus status, String remoteId, String url, Segment segment) {
		static Asset waiting(String provider, Segment segment) {
			return new Asset(provider, AssetStatus.WAITING, null, null, segment);
		}

		Asset withStatus(AssetStatus status, String remoteId, String url) {
			return new Asset(provider, status, remoteId, url, segment);
		}
	}

	record Job(UUID id, String prompt, Status status, Selection selection, Script script, List<Asset> assets,
			String errorCode, String leaseToken, String audioUpload, String savedScript) {
		String scriptRevision() {
			return savedScript == null ? null : digest(savedScript.getBytes(StandardCharsets.UTF_8));
		}

		boolean scriptEditable() {
			return script != null && (status == Status.REVIEW || status == Status.VIDEO_FAILED)
					&& assets.stream().allMatch(asset -> asset.status() == AssetStatus.WAITING);
		}

		View view(VideoPlan videoPlan) {
			return new View(prompt, status, selection, script, scriptRevision(), scriptEditable(), videoPlan,
					(int) assets.stream().filter(asset -> asset.status() == AssetStatus.READY).count(), assets.size(), audioUpload != null, errorCode);
		}
	}

	static String digest(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private Studio() {}
}
