package com.trendswhat.hypebe.studio.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.studio.domain.SegmentPlanner;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.domain.StudioRedo;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.stereotype.Component;

import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;

@Component
public class StudioQueries {
	private final StudioRepository jobs;
	private final StudioProviders providers;
	private final StudioFiles files;
	private final LocalStoryboards local;

	public StudioQueries(StudioRepository jobs, StudioProviders providers, StudioFiles files,
			Optional<LocalStoryboards> local) {
		this.jobs = jobs;
		this.providers = providers;
		this.files = files;
		this.local = local.orElse(null);
	}

	public boolean activeFlow(UUID id) {
		return jobs.activeFlow(id);
	}

	public Studio.Job load(UUID id, long owner) {
		return jobs.find(id, owner).orElseThrow(DomainException::missing);
	}

	public Studio.Version editorSource(Studio.Job job, UUID version) {
		var source = pictureSource(jobs, job, version);
		if (!Files.isRegularFile(files.video(job.id(), source.mediaId()))) {
			throw DomainException.missing();
		}
		return source;
	}

	boolean openAiAvailable() {
		if (local == null || !local.lookupEnabled()) return false;
		var writer = providers.script("openai");
		return writer != null && writer.available();
	}

	public static Studio.Version pictureSource(StudioRepository jobs, Studio.Job job, UUID version) {
		if (version != null) return findVersion(jobs, job, version);
		// Edits must name their version explicitly once a project has published versions.
		if (job.publishedRenderId() != null) throw DomainException.conflict();
		return unversioned(job).orElseThrow(DomainException::conflict);
	}

	private static Optional<Studio.Version> unversioned(Studio.Job job) {
		if (job.status() != COMPLETE || job.script() == null) return Optional.empty();
		return Optional.of(new Studio.Version(null, true, job.selection(), job.script(), job.assets(), job.audioUpload(), List.of()));
	}

	private static Studio.Version findVersion(StudioRepository jobs, Studio.Job job, UUID version) {
		return jobs.findVersion(job.id(), version).orElseThrow(DomainException::missing);
	}

	public Studio.Version playback(Studio.Job job, UUID version) {
		var id = version == null ? job.publishedRenderId() : version;
		if (id != null) return findVersion(jobs, job, id);
		return unversioned(job).orElseThrow(DomainException::missing);
	}

	public static Studio.Version published(Studio.Job job, List<Studio.Version> versions) {
		if (job.publishedRenderId() == null) return unversioned(job).orElse(null);
		return versions.stream().filter(version -> job.publishedRenderId().equals(version.id())).findFirst().orElse(null);
	}

	public boolean hasVersionPhotos(UUID flow, Studio.Version version) {
		return version.script().cuts().stream().allMatch(cut -> cut.photo() != null
				&& Files.isRegularFile(files.photo(flow, cut.photo())));
	}

	private StudioDtos.Renders renders(Studio.Job job) {
		if (job.status() != COMPLETE && job.publishedRenderId() == null) return null;
		var versions = job.publishedRenderId() == null ? List.<Studio.Version>of() : jobs.versions(job.id());
		var base = published(job, versions);
		var media = providers.video();
		Studio.RedoPlan plan = null;
		if (base != null && media != null && hasVersionPhotos(job.id(), base)) {
			var full = StudioRedo.full(base, media);
			plan = new Studio.RedoPlan(media.id(), media.available(), full.isEmpty() ? null : full.size(),
					Studio.VideoWork.of(full, media), StudioRedo.clips(base, media));
		}
		return new StudioDtos.Renders(job.publishedRenderId(), job.renderId(), job.replacedSegments(),
				versions.stream().map(StudioDtos.VersionView::from).toList(), plan);
	}

	public StudioDtos.View view(UUID id, long owner) {
		return view(load(id, owner));
	}

	public StudioDtos.View view(Studio.Job raw) {
		var job = local != null && raw.publishedRenderId() != null ? local.source(raw) : raw;
		var submitted = videoAssetsForPlan(job);
		var media = submitted.isEmpty() ? providers.video() : providers.video(submitted.getFirst().provider());
		var track = job.audioAsset();
		var music = track == null ? providers.music() : providers.music(track.provider());
		var musicId = track == null ? music == null ? null : music.id() : track.provider();
		var newAudio = local == null && job.usesGeneratedMusic() && (track == null || track.needsSubmission())
				? new Studio.AudioWork(musicId, music == null ? null : music.estimateUsd(Studio.TOTAL_SECONDS))
				: null;
		Studio.VideoPlan plan = null;
		if (!submitted.isEmpty()) {
			int ready = (int) submitted.stream().filter(asset -> asset.status() == Studio.AssetStatus.READY).count();
			var segments = submitted.stream().map(Studio.Asset::segment).toList();
			plan = new Studio.VideoPlan(segments,
					submitted.stream().map(Studio.Asset::status).toList(),
					submitted.stream().map(asset -> asset.status() == Studio.AssetStatus.READY ? Integer.valueOf(100) : asset.progress()).toList(),
					ready,
					media == null ? null : media.maximumSeconds(), media == null ? null : media.maximumReferences(),
					continuityBreaks(job.script(), segments),
					Studio.VideoWork.of(submitted.stream().filter(Studio.Asset::needsSubmission).map(Studio.Asset::segment).toList(), media),
					submitted.getFirst().provider(), newAudio);
		} else if (local != null && job.script() != null && job.selection() != null
				&& (job.status() == REVIEW || job.status() == VIDEO_PENDING || job.status() == VIDEO_FAILED)
				&& job.script().cuts().stream().noneMatch(cut -> cut.photo() == null)) {
			var cuts = job.script().cuts();
			var segments = IntStream.range(0, cuts.size()).mapToObj(index -> {
				var cut = cuts.get(index);
				return new Studio.Segment(cut.startSecond(), cut.endSecond(), cut.endSecond() - cut.startSecond(),
						List.of(new Studio.Shot(index, cut.startSecond(), cut.endSecond())));
			}).toList();
			newAudio = job.usesGeneratedMusic() ? new Studio.AudioWork("ace-step-local", java.math.BigDecimal.ZERO) : null;
			plan = new Studio.VideoPlan(segments, List.of(), List.of(), 0, null, null, List.of(),
					new Studio.VideoWork(Studio.TOTAL_SECONDS, java.math.BigDecimal.ZERO), "local-photo", newAudio);
		} else if (media != null && job.script() != null && job.script().cuts().stream().noneMatch(cut -> cut.photo() == null)) {
			try {
				var segments = SegmentPlanner.plan(job.script().cuts(), media.minimumSeconds(), media.maximumSeconds(),
						media.maximumReferences(), media.reusesImageReferences());
				plan = new Studio.VideoPlan(segments, List.of(), List.of(), 0, media.maximumSeconds(),
						media.maximumReferences(), continuityBreaks(job.script(), segments),
						Studio.VideoWork.of(segments, media), media.id(), newAudio);
			} catch (IllegalArgumentException ignored) {
				// The selected model cannot cover this timeline with its current limits.
			}
		}
		String revision = job.script() == null ? null : Studio.digest(("%s\n%s\n%s\n%s\n%s\n%s\n%s\n%s".formatted(
				job.scriptRevision(), job.selection().audioMode(), job.audioUpload(), plan == null ? null : plan.provider(), newAudio,
				plan == null ? "" : plan.segments(), plan == null ? "" : plan.plannedSubmissions(),
				plan == null ? "" : plan.newWork())).getBytes(StandardCharsets.UTF_8));
		var creation = local == null ? null : new StudioDtos.Creation(openAiAvailable(), local.instrumentalAvailable(), false,
				Studio.LOCAL_OPENAI.equals(job.scriptProvider()) ? "openai" : job.localPipeline() ? "local" : null);
		return StudioDtos.View.from(job, plan, revision, renders(job), local != null || (media != null && media.canUseLocalPhotos()),
				local != null, creation);
	}

	public List<Studio.Asset> videoAssetsForPlan(Studio.Job job) {
		var assets = job.assets().stream().filter(asset -> asset.segment() != null).toList();
		var selected = providers.video();
		if (job.status() == VIDEO_FAILED && job.publishedRenderId() == null && selected != null
				&& assets.stream().anyMatch(asset -> !selected.id().equals(asset.provider()))) {
			return List.of();
		}
		return assets;
	}

	static private List<Integer> continuityBreaks(Studio.Script script, List<Studio.Segment> segments) {
		return segments.stream().skip(1).map(Studio.Segment::startSecond).filter(second ->
				StudioRedo.linkedAt(script.cuts(), second)).toList();
	}
}
