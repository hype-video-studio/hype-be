package com.trendswhat.hypebe.studio.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class StudioRepository {
	private final VideoQuota quota;

	private static final TypeReference<List<Studio.Asset>> ASSETS = new TypeReference<>() {};
	private static final TypeReference<List<Integer>> SEGMENTS = new TypeReference<>() {};
	private final StudioMapper db;
	private final ObjectMapper json;
	private final StudioTimelineRepository timelines;

	public StudioRepository(StudioMapper db, ObjectMapper json, StudioTimelineRepository timelines, VideoQuota quota) {
		this.quota = quota;
		this.db = db;
		this.json = json;
		this.timelines = timelines;
	}

	public Optional<Studio.Job> find(UUID id, long owner) {
		return db.find(id.toString(), owner).map(this::job);
	}

	public boolean activeFlow(UUID id) {
		return db.activeFlow(id.toString());
	}

	@Transactional
	public void requestScript(UUID id, long owner, Studio.Selection selection, String provider) {
		var locked = db.lockIdeas(id.toString(), owner).map(row -> matchesCard(selection, row.ideas(), provider));
		if (locked.isEmpty()) throw DomainException.missing();
		if (!locked.get()) throw DomainException.conflict();
		var status = find(id, owner).orElseThrow().status();
		if (status != null && status != Studio.Status.SCRIPT_FAILED) return;
		db.requestScript(id.toString(), provider, json.writeValueAsString(selection));
	}

	/** Authorize exactly the still-editable revision before an explicit, uncached alternative. */
	@Transactional
	public void requireEditablePhoto(Studio.Job job, long owner) {
		var current = db.requireEditablePhoto(job.id().toString(), owner, job.status().name(), job.savedScript(), job.savedAssets());
		if (current.isEmpty()) throw DomainException.conflict();
	}

	boolean matchesCard(Studio.Selection selection, String ideas) {
		return matchesCard(selection, ideas, null);
	}

	public boolean matchesCard(Studio.Selection selection, String ideas, String provider) {
		if (selection == null || ideas == null) return false;
		var card = selection.savedCard(json.readValue(ideas, FlowIdeas.class).ideas());
		if (Studio.LOCAL_OPENAI.equals(provider)) {
			return Studio.approvedRoute(card, selection.itinerary()).equals(selection.itinerary());
		}
		return card.itinerary().equals(selection.itinerary());
	}

	@Transactional
	public boolean requestVideo(Studio.Job job, long owner, List<Studio.Asset> assets) {
		if (!updateRenderState(job, owner, Studio.Status.VIDEO_PENDING, job.selection(), job.audioUpload(), assets)) return false;
		quota.reserve(owner, job.id(), false);
		return true;
	}

	public List<Studio.Version> versions(UUID flow) {
		return db.versions(flow.toString()).stream().map(this::version).toList();
	}

	public Optional<Studio.Version> findVersion(UUID flow, UUID version) {
		return db.findVersion(flow.toString(), version.toString()).map(this::version);
	}

	@Transactional
	public boolean requestReplacement(Studio.Job job, long owner, UUID requestId, Studio.Version base,
			List<Studio.Asset> assets, List<Integer> replaced) {
		UUID published = base.id() == null ? UUID.randomUUID() : base.id();
		boolean started = db.requestReplacement(
				job.id().toString(),
				owner,
				requestId.toString(),
				published.toString(),
				json.writeValueAsString(replaced),
				job.status().name(),
				id(job.renderId()),
				id(job.publishedRenderId()),
				job.savedAssets(),
				job.savedScript(),
				json.writeValueAsString(base.selection()),
				json.writeValueAsString(base.script()),
				base.audioUpload(),
				json.writeValueAsString(assets)) == 1;
		if (!started) return false;
		quota.reserve(owner, job.id(), false);
		if (base.id() == null) {
			db.saveOriginal(
				job.id().toString(),
				published.toString(),
				job.savedSelection(),
				job.savedScript(),
				json.writeValueAsString(job.assets()),
				job.audioUpload());
		}
		timelines.snapshot(job.id(), base.timelineKey(), requestId);
		return true;
	}

	public boolean publish(Studio.Job job, long owner, UUID version) {
		return db.publish(job.id().toString(), owner, version.toString(), id(job.publishedRenderId())) == 1;
	}

	public boolean updateRenderState(Studio.Job job, long owner, Studio.Status status, Studio.Selection selection,
			String upload, List<Studio.Asset> assets) {
		return db.updateRenderState(
				job.id().toString(),
				owner,
				job.leaseToken(),
				status == Studio.Status.VIDEO_PENDING && job.localPipeline()
						&& assets.isEmpty() ? "LOCAL_COMPOSE" : null,
				job.savedScript(),
				job.savedAssets(),
				job.savedSelection(),
				json.writeValueAsString(selection),
				status.name(),
				job.status().name(),
				job.audioUpload(),
				upload,
				assets.isEmpty() ? null : json.writeValueAsString(assets)) == 1;
	}

	public boolean updateScript(Studio.Job job, long owner, Studio.Script script) {
		return saveScript(job, owner, script, Studio.Status.REVIEW);
	}

	public boolean queueReferenceRetry(Studio.Job job, long owner) {
		return saveScript(job, owner, job.script(), Studio.Status.SCRIPT_PENDING);
	}

	public boolean updateScriptAndPrepare(Studio.Job job, long owner, Studio.Script script) {
		return saveScript(job, owner, script, Studio.Status.SCRIPT_PENDING);
	}

	record PreviousPhoto(int index, String current, Studio.Photo photo) {}

    @Transactional
    public boolean replacePhoto(Studio.Job job, long owner, Studio.Script script, int index, boolean prepare) {
        var before = job.script().cuts().get(index).photo();
        if (!saveScript(job, owner, script, prepare ? Studio.Status.SCRIPT_PENDING : Studio.Status.REVIEW)) return false;
        if (before != null) {
            var previous = new PreviousPhoto(index, script.cuts().get(index).photo().url(), before);
            db.replacePhoto(json.writeValueAsString(previous), job.id().toString());
        }
        return true;
    }

    public Optional<Studio.Photo> previousPhoto(Studio.Job job, int index) {
        var current = job.script().cuts().get(index).photo();
        if (current == null) return Optional.empty();
        return db.previousPhoto(job.id().toString())
                .map(value -> json.readValue(value, PreviousPhoto.class))
                .filter(value -> value.index() == index && current.url().equals(value.current()))
                .map(PreviousPhoto::photo);
    }

    private boolean saveScript(Studio.Job job, long owner, Studio.Script script, Studio.Status next) {
		String phase = next == Studio.Status.SCRIPT_PENDING && job.localPipeline() ? "PHOTO_LOOKUP"
				: job.pendingImageDecision(script) ? job.errorCode() : null;
		return db.saveScript(
				json.writeValueAsString(script),
				job.savedScript(),
				job.savedAssets(),
				next.name(),
				phase,
				job.id().toString(),
				owner,
				job.status().name()) == 1;
	}

	public Optional<Studio.Job> claim() {
		return claim(null);
	}

	public Optional<Studio.Job> claimLocalPhotos() {
		return claim(Studio.Status.SCRIPT_PENDING);
	}

	public Optional<Studio.Job> claimLocalVideo() {
		return claim(Studio.Status.VIDEO_PENDING);
	}

	public Optional<Long> localVideoOwner(Studio.Job job) {
		return db.localVideoOwner(job.id().toString(), job.leaseToken());
	}

	private Optional<Studio.Job> claim(Studio.Status localStatus) {
		var queue = localStatus == null ? "provider" : localStatus.name();
		var id = db.nextJob(queue);
		if (id.isEmpty()) return Optional.empty();
		var token = UUID.randomUUID().toString();
		if (db.acquireLease(queue, token, id.get()) == 0) return Optional.empty();
		return db.leasedJob(id.get(), token).map(this::job);
	}

	public boolean checkpoint(Studio.Job job, List<Studio.Asset> assets) {
		return db.checkpoint(json.writeValueAsString(assets), job.id().toString(), job.leaseToken()) == 1;
	}

	public Studio.Script providerDraft(UUID id) {
		return db.providerDraft(id.toString())
				.map(value -> json.readValue(value, Studio.Script.class)).orElse(null);
	}

	public boolean checkpointScript(Studio.Job job, Studio.Script script) {
		return checkpointScript(job, script, null);
	}

	public boolean checkpointScript(Studio.Job job, Studio.Script script, String phase) {
		return db.checkpointScript(job.script() == null, phase, json.writeValueAsString(script), job.id().toString(), job.leaseToken()) == 1;
	}

	public boolean beginScriptSubmission(Studio.Job job) {
		var approved = db.ideas(job.id().toString()).map(row -> matchesCard(job.selection(), row.ideas(), job.scriptProvider()));
		if (!approved.orElse(false)) throw DomainException.conflict();
		return db.beginScriptSubmission(job.id().toString(), job.leaseToken()) == 1;
	}

	@Transactional
	public void finish(Studio.Job job, Studio.Status status, Studio.Script script, String error, int delaySeconds) {
		int updated = db.finish(
				status.name(),
				script == null ? null : json.writeValueAsString(script),
				error,
				delaySeconds,
				job.id().toString(),
				job.leaseToken());
		if (updated == 1 && job.status() == Studio.Status.VIDEO_PENDING && status != Studio.Status.VIDEO_PENDING) {
			long owner = db.owner(job.id().toString());
			if (status == Studio.Status.COMPLETE) quota.complete(owner, job.id());
			else quota.release(owner, job.id());
		}
		if (updated == 1 && status == Studio.Status.COMPLETE && job.renderId() != null) {
			db.publishRender(job.id().toString(), job.renderId().toString());
		}
	}

	private Studio.Job job(StudioMapper.JobRow row) {
		var status = row.status();
		var selection = row.selection();
		var script = row.script();
		var assets = row.assets();
		return new Studio.Job(UUID.fromString(row.id()), row.prompt(),
				status == null ? null : Studio.Status.valueOf(status),
				selection == null ? null : json.readValue(selection, Studio.Selection.class),
				script == null ? null : json.readValue(script, Studio.Script.class),
				assets == null ? List.of() : json.readValue(assets, ASSETS),
				row.errorCode(), row.leaseToken(), row.audioUpload(), script, assets,
				row.scriptProvider(), selection, uuid(row.renderId()),
				uuid(row.publishedRenderId()), segments(row.replacedSegments()));
	}

	private List<Integer> segments(String saved) {
		return saved == null ? List.of() : json.readValue(saved, SEGMENTS);
	}

	private Studio.Version version(StudioMapper.VersionRow row) {
		return new Studio.Version(UUID.fromString(row.id()), row.legacy(),
				json.readValue(row.selection(), Studio.Selection.class),
				json.readValue(row.script(), Studio.Script.class),
				json.readValue(row.assets(), ASSETS), row.audioUpload(),
				segments(row.replacedSegments()));
	}

	private static UUID uuid(String saved) { return saved == null ? null : UUID.fromString(saved); }

	private static String id(UUID value) { return value == null ? null : value.toString(); }
}
