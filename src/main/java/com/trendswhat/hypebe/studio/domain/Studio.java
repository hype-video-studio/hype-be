package com.trendswhat.hypebe.studio.domain;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.ProductionScenes;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.IdeaIdentity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class Studio {
	public static final long MAX_PHOTO_BYTES = StudioVisual.Kind.PHOTO.maxBytes;
	public static final int TOTAL_SECONDS = StudioTimeline.TOTAL_SECONDS;
	public static final int MIN_CUTS = 3;
	public static final int MAX_CUTS = 8;

	public static final String LOCAL_OPENAI = "local-openai";

	public enum Status { SCRIPT_PENDING, SCRIPT_FAILED, REVIEW, VIDEO_PENDING, VIDEO_FAILED, VIDEO_UNCERTAIN, COMPLETE }

	public enum AudioMode { SILENT, INSTRUMENTAL, VOCAL }

	public record Selection(
			@JsonAlias("kind") @NotBlank String ideaId,
			@NotBlank @Size(max = 160) String title,
			@NotBlank @Size(max = 500) String hook,
			@NotNull AudioMode audioMode,
			@Size(max = MAX_CUTS) List<@NotBlank @Size(max = 100) String> itinerary,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) @Size(max = 300) String direction,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) Boolean general) {
		public Selection(String ideaId, String title, String hook, AudioMode audioMode, List<String> itinerary, String direction) {
			this(ideaId, title, hook, audioMode, itinerary, direction, false);
		}

		public Selection(String ideaId, String title, String hook, AudioMode audioMode, List<String> itinerary) {
			this(ideaId, title, hook, audioMode, itinerary, null);
		}

		public Selection(String ideaId, String title, String hook, AudioMode audioMode) {
			this(ideaId, title, hook, audioMode, List.of());
		}

		public Selection {
			ideaId = IdeaIdentity.normalize(ideaId, title, hook);
			general = Boolean.TRUE.equals(general);
			itinerary = itinerary == null ? List.of() : List.copyOf(itinerary);
			direction = direction == null || direction.isBlank() ? null : direction.strip();
		}

		// Muting and copying the script never schedule a new score.
		public Selection withoutScore() {
			return audioMode == AudioMode.SILENT ? this : new Selection(ideaId, title, hook, AudioMode.SILENT, itinerary, direction, general);
		}

		public FlowIdeas.Idea savedCard(List<FlowIdeas.Idea> cards) {
			if (cards == null) throw DomainException.conflict();
			return cards.stream().filter(card -> card.id().equals(ideaId)
					&& card.title().equals(title) && card.hook().equals(hook)).findFirst()
					.orElseThrow(DomainException::conflict);
		}
	}

	public static List<String> approvedRoute(FlowIdeas.Idea idea, List<String> request) {
		var allowed = idea.treatment() == null ? idea.itinerary() : idea.treatment().choices();
		var route = request.isEmpty() ? idea.itinerary() : request;
		if (!allowed.containsAll(route) || route.size() != idea.itinerary().size() || route.stream().distinct().count() != route.size())
			throw new DomainException(DomainException.Reason.INVALID_ROUTE);
		return route;
	}

	public record Destination(String name, String english) {}

	public record Draft(String title, String musicStyle, List<DraftCut> cuts, Destination destination) {
		public Draft(String title, String musicStyle, List<DraftCut> cuts) {
			this(title, musicStyle, cuts, null);
		}
	}

	public record DraftCut(String title, String place, String scene, String motion, String lyric, Integer seconds,
			Boolean continuePrevious, String placeEnglish) {
		public DraftCut(String title, String place, String scene, String motion, String lyric, Integer seconds, Boolean continuePrevious) {
			this(title, place, scene, motion, lyric, seconds, continuePrevious, null);
		}
	}

	public enum PhotoOrigin { AI, UPLOAD }

	public record Photo(String url, String sourceUrl, String credit, String license, String licenseUrl, Long placeId,
			String contentHash, @JsonInclude(JsonInclude.Include.NON_NULL) PhotoOrigin origin,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean selected) {
		Photo(String url, String sourceUrl, String credit, String license, String licenseUrl, Long placeId,
				String contentHash, PhotoOrigin origin) {
			this(url, sourceUrl, credit, license, licenseUrl, placeId, contentHash, origin, null);
		}

		public boolean titleCard() { return url != null && url.startsWith("urn:hype:card:"); }
		public boolean pinned() { return origin == PhotoOrigin.UPLOAD || Boolean.TRUE.equals(selected); }

		public Photo picked() {
			return new Photo(url, sourceUrl, credit, license, licenseUrl, placeId, contentHash, origin, true);
		}

		public Photo(String url, String sourceUrl, String credit, String license) {
			this(url, sourceUrl, credit, license, null, null, null);
		}

		public Photo(String url, String sourceUrl, String credit, String license, String licenseUrl, Long placeId,
				String contentHash) {
			this(url, sourceUrl, credit, license, licenseUrl, placeId, contentHash, null);
		}

		public Photo withHash(String hash) {
			return new Photo(url, sourceUrl, credit, license, licenseUrl, placeId, hash, origin, selected);
		}

		public static Photo local(PhotoOrigin origin, String key, String hash) {
			return new Photo("urn:hype:reference:" + origin + ":" + key, null,
					origin == PhotoOrigin.AI ? "OpenAI" : "사용자 제공",
					origin == PhotoOrigin.AI ? "AI 생성" : "직접 업로드", null, null, hash, origin);
		}
	}

	public record Cut(String title, String place, String scene, String motion, String lyric, Photo photo,
			int startSecond, int endSecond, boolean continuePrevious,
			@JsonInclude(JsonInclude.Include.NON_NULL) String placeEnglish,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean sourceSound) {
		public Cut(String title, String place, String scene, String motion, String lyric, Photo photo,
				int startSecond, int endSecond, boolean continuePrevious, String placeEnglish) {
			this(title, place, scene, motion, lyric, photo, startSecond, endSecond, continuePrevious, placeEnglish, null);
		}

		public Cut(String title, String place, String scene, String motion, String lyric, Photo photo,
				int startSecond, int endSecond, boolean continuePrevious) {
			this(title, place, scene, motion, lyric, photo, startSecond, endSecond, continuePrevious, null);
		}

		public Cut withPhoto(Photo source) {
			return new Cut(title, place, scene, motion, lyric, source, startSecond, endSecond, continuePrevious, placeEnglish, sourceSound);
		}

		public boolean continuesMotionFrom(Cut previous) {
			return continuePrevious && place.equals(previous.place()) && ShotLight.compatible(previous, this);
		}

		public boolean continuesFrom(Cut previous) {
			return continuesMotionFrom(previous) && photo != null && previous.photo() != null
					&& photo.url().equals(previous.photo().url());
		}
	}

	public record Shot(int cutIndex, int startSecond, int endSecond) {}

	public record Segment(int startSecond, int endSecond, int renderSeconds, List<Shot> shots) {
		public int seconds() { return endSecond - startSecond; }
	}

	public record Script(String title, String musicStyle, List<Cut> cuts,
			@JsonInclude(JsonInclude.Include.NON_NULL) Destination destination,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean titleCaptions) {
		public Script(String title, String musicStyle, List<Cut> cuts, Destination destination) {
			this(title, musicStyle, cuts, destination, null);
		}

		public Script(String title, String musicStyle, List<Cut> cuts) {
			this(title, musicStyle, cuts, null);
		}

		public boolean hasSourceSound() {
			return cuts.stream().anyMatch(cut -> Boolean.TRUE.equals(cut.sourceSound()));
		}

		public Script clearDisconnectedPhotoReuse() {
			var used = new HashSet<String>();
			var checked = new ArrayList<Cut>(cuts.size());
			for (var cut : cuts) {
				var photo = cut.photo();
				if (photo != null && !used.add(photo.url())
						&& (checked.isEmpty() || !cut.continuesFrom(checked.getLast()))) {
					cut = cut.withPhoto(null);
				}
				checked.add(cut);
			}
			return withCuts(List.copyOf(checked));
		}

		public Script withCuts(List<Cut> updated) {
			return new Script(title, musicStyle, updated, destination, titleCaptions);
		}

		public Script reorder(List<Integer> order) {
			var original = cuts;
			if (order.size() != original.size() || order.stream().distinct().count() != original.size()
					|| order.stream().anyMatch(index -> index < 0 || index >= original.size())) {
				throw new IllegalArgumentException("Expected a permutation of storyboard cuts");
			}
			var cuts = new java.util.ArrayList<Cut>(order.size());
			int start = 0;
			int previous = -1;
			for (int index : order) {
				var source = original.get(index);
				int end = start + source.endSecond() - source.startSecond();
				boolean connected = previous >= 0 && previous == index - 1 && source.continuePrevious();
				cuts.add(new Cut(source.title(), source.place(), source.scene(), source.motion(), source.lyric(),
						source.photo(), start, end, connected, source.placeEnglish(), source.sourceSound()));
				start = end;
				previous = index;
			}
			return withCuts(List.copyOf(cuts));
		}
	}

	public record VideoWork(int seconds, @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal estimatedUsd) {
		public static VideoWork of(List<Segment> segments, MediaGenerator model) {
			int seconds = segments.stream().mapToInt(Segment::renderSeconds).sum();
			return seconds == 0 ? null : new VideoWork(seconds, model == null ? null : model.estimateUsd(seconds));
		}
	}

	public record AudioWork(String provider, @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal estimatedUsd) {}

	public record VideoPlan(List<Segment> segments, List<AssetStatus> segmentStatuses, List<Integer> segmentProgress, int readySegments,
			Integer maximumSeconds, Integer maximumReferences, List<Integer> continuityBreaks, VideoWork newWork,
			String provider, AudioWork newAudio) {
		public List<Segment> plannedSubmissions() {
			if (segmentStatuses.isEmpty()) return segments;
			return IntStream.range(0, segments.size())
					.filter(index -> segmentStatuses.get(index) == AssetStatus.WAITING || segmentStatuses.get(index) == AssetStatus.FAILED)
					.mapToObj(segments::get).toList();
		}

		@JsonProperty("estimatedTotalUsd")
		@JsonInclude(JsonInclude.Include.NON_NULL)
		public BigDecimal estimatedTotalUsd() {
			if (newWork == null && newAudio == null) return null;
			var video = newWork == null ? BigDecimal.ZERO : newWork.estimatedUsd();
			var audio = newAudio == null ? BigDecimal.ZERO : newAudio.estimatedUsd();
			return video == null || audio == null ? null : video.add(audio);
		}
	}

	public record RedoPlan(String provider, boolean available, Integer fullRequests, VideoWork fullWork, List<ClipRedo> clips) {}

	public record ClipRedo(int index, List<Integer> segments, List<Integer> cuts, VideoWork work) {}

	public record Version(UUID id, boolean legacy, Selection selection, Script script, List<Asset> assets,
			String audioUpload, List<Integer> replacedSegments) {
		public UUID mediaId() { return legacy ? null : id; }

		public String timelineKey() { return legacy ? "legacy" : id.toString(); }

		public List<StudioTimeline.SourceCut> sourceCuts() {
			var shots = ProductionScenes.read(script);
			return shots.isEmpty() ? scriptCuts() : shots;
		}

		public List<StudioTimeline.SourceCut> scriptCuts() {
			boolean captions = !Boolean.FALSE.equals(script.titleCaptions());
			return script.cuts().stream().map(cut -> {
				boolean useLyric = audioUpload == null && cut.lyric() != null && !cut.lyric().isBlank();
				String caption = captions ? (useLyric ? cut.lyric() : cut.title()) : "";
				return new StudioTimeline.SourceCut(cut.title(), caption, cut.startSecond() * StudioTimeline.FRAMES_PER_SECOND,
						cut.endSecond() * StudioTimeline.FRAMES_PER_SECOND, cut.photo() != null);
			}).toList();
		}
	}

	public enum AssetStatus { WAITING, SUBMITTING, SUBMITTED, READY, FAILED }

	public record Asset(String provider, AssetStatus status, String remoteId, String url, Segment segment,
			String contentHash, int retryCount, long submittedAt, Integer progress) {
		public Asset(String provider, AssetStatus status, String remoteId, String url, Segment segment,
				String contentHash, int retryCount, long submittedAt) {
			this(provider, status, remoteId, url, segment, contentHash, retryCount, submittedAt, null);
		}

		public Asset withProgress(Integer reported) {
			if (reported == null || reported < 0 || reported > 100) return this;
			int percent = Math.min(99, reported);
			if (progress != null && progress >= percent) return this;
			return new Asset(provider, status, remoteId, url, segment, contentHash, retryCount, submittedAt, percent);
		}

		public static Asset waiting(String provider, Segment segment) {
			return new Asset(provider, AssetStatus.WAITING, null, null, segment, null, 0, 0);
		}

		public Asset withStatus(AssetStatus status, String remoteId, String url) {
			long submitted = status == AssetStatus.SUBMITTED && submittedAt == 0
					? java.time.Instant.now().getEpochSecond() : submittedAt;
			return new Asset(provider, status, remoteId, url, segment, null, 0, submitted);
		}

		public Asset deferred() {
			return new Asset(provider, status, remoteId, url, segment, contentHash, retryCount + 1, submittedAt, progress);
		}

		public Asset stored(String hash) {
			return new Asset(provider, AssetStatus.READY, remoteId, null, segment, hash, 0, submittedAt);
		}

		public Asset forPolling() {
			long started = submittedAt == 0 ? java.time.Instant.now().getEpochSecond() : submittedAt;
			return new Asset(provider, AssetStatus.SUBMITTED, remoteId, null, segment, contentHash, retryCount, started, progress);
		}

		public Asset retry() {
			if (status == AssetStatus.FAILED) return waiting(provider, segment);
			long started = status == AssetStatus.SUBMITTED ? java.time.Instant.now().getEpochSecond() : submittedAt;
			return new Asset(provider, status, remoteId, url, segment, contentHash, 0, started, progress);
		}

		public boolean needsSubmission() {
			return status == AssetStatus.WAITING || status == AssetStatus.FAILED;
		}
	}

	public record Job(UUID id, String prompt, Status status, Selection selection, Script script, List<Asset> assets,
			String errorCode, String leaseToken, String audioUpload, String savedScript, String savedAssets,
			String scriptProvider, String savedSelection, UUID renderId, UUID publishedRenderId,
			List<Integer> replacedSegments) {
		public Job(UUID id, String prompt, Status status, Selection selection, Script script, List<Asset> assets,
				String errorCode, String leaseToken, String audioUpload, String savedScript, String savedAssets,
				String scriptProvider, String savedSelection) {
			this(id, prompt, status, selection, script, assets, errorCode, leaseToken, audioUpload, savedScript,
					savedAssets, scriptProvider, savedSelection, null, null, List.of());
		}
		public String scriptRevision() {
			return savedScript == null ? null : digest(savedScript.getBytes(StandardCharsets.UTF_8));
		}

		public boolean general() {
			return selection != null && selection.general();
		}

		public boolean localPipeline() {
			return "local".equals(scriptProvider) || LOCAL_OPENAI.equals(scriptProvider);
		}

		// Retitling a cut, uploading a different image or moving an existing gap should not
		// silently submit another paid request for a previously unsuccessful place.
		public boolean needsPhotoWork(Script updated, boolean local) {
			// A different edit must not replay a paid request whose outcome is unknown.
			if (general() || pendingImageDecision(updated)) return false;
			var gaps = new ArrayList<String>();
			if (local) {
				for (var cut : script.cuts()) if (cut.photo() == null) gaps.add(cut.place());
			}
			for (var cut : updated.cuts()) {
				if (cut.photo() == null && !gaps.remove(cut.place())) return true;
			}
			return false;
		}

		public boolean pendingImageDecision(Script updated) {
			return localPipeline() && ("IMAGE_RESPONSE_UNCERTAIN".equals(errorCode) || "IMAGE_REQUEST_FAILED".equals(errorCode))
					&& updated.cuts().stream().anyMatch(cut -> cut.photo() == null);
		}

		public boolean usesGeneratedMusic() {
			return selection != null && audioUpload == null && selection.audioMode() != AudioMode.SILENT;
		}

		public Asset audioAsset() {
			return assets.stream().filter(asset -> asset.segment() == null).findFirst().orElse(null);
		}

		// A copy reopens the source photos and script, never the rendered motion or imported media.
		public boolean canCopyStoryboard() {
			return (status == Status.COMPLETE || status == Status.VIDEO_FAILED) && renderId == null
					&& (publishedRenderId == null || (localPipeline() && status == Status.COMPLETE))
					&& script != null && selection != null && script.titleCaptions() == null && !script.hasSourceSound()
					&& script.cuts().size() >= MIN_CUTS && script.cuts().size() <= MAX_CUTS
					&& (assets.isEmpty() || status == Status.VIDEO_FAILED)
					&& script.cuts().stream().allMatch(c -> c.photo() != null && !c.photo().url().startsWith("urn:hype:sample:"));
		}

		public boolean canCopyStoryboard(String revision) {
			var expected = publishedRenderId == null ? scriptRevision() : generationRevision();
			return revision != null && revision.equals(expected) && canCopyStoryboard();
		}

		// A saved default may change without a script edit. Bind a new generation to both.
		public String generationRevision() {
			// A published id already binds the soundtrack, even when it differs from the last attempt.
			if (publishedRenderId != null) return digest((scriptRevision() + "|" + publishedRenderId).getBytes(StandardCharsets.UTF_8));
			boolean score = status != Status.COMPLETE && usesGeneratedMusic() && script != null && MusicPresets.supports(script.musicStyle());
			if (audioUpload == null && !score) return scriptRevision();
			return digest((scriptRevision() + "|" + audioUpload + "|" + score).getBytes(StandardCharsets.UTF_8));
		}

		// Completed projects keep a copy of the original movie, including its recorded audio.
		// Replacing a shot therefore does not need to reconstruct the other shots from their covers.
		public boolean canGenerateShots() {
			if (script == null || selection == null || savedScript == null
					|| script.cuts().isEmpty() || script.cuts().size() > MAX_CUTS || script.cuts().stream().anyMatch(c -> c.photo() == null))
				return false;
			if (status == Status.COMPLETE) return true;
			return renderId == null && publishedRenderId == null && (scriptEditable() || canCopyStoryboard());
		}

		public boolean scriptEditable() {
			return renderId == null && script != null && (status == Status.REVIEW || status == Status.VIDEO_FAILED)
					&& assets.stream().allMatch(asset -> asset.status() == AssetStatus.WAITING);
		}

		public boolean audioRecoverable() {
			return renderId == null && (status == Status.REVIEW || status == Status.VIDEO_FAILED
					|| (status == Status.VIDEO_UNCERTAIN
					&& assets.stream().anyMatch(asset -> asset.status() == AssetStatus.SUBMITTING && asset.segment() == null)
					&& assets.stream().noneMatch(asset -> asset.status() == AssetStatus.SUBMITTING && asset.segment() != null)));
		}
	}

	public static String digest(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private Studio() {}
}
