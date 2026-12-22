package com.trendswhat.hypebe.studio.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.repository.StudioTimelineRepository;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class StudioRepository {
	public enum ScriptRequest { QUEUED, ALREADY_QUEUED, LIMIT_REACHED, MISSING }

	private static final int DAILY_SCRIPT_LIMIT = 20;
	private static final TypeReference<List<Studio.Asset>> ASSETS = new TypeReference<>() {};
	private static final TypeReference<List<Integer>> SEGMENTS = new TypeReference<>() {};
	private final JdbcClient db;
	private final ObjectMapper json;
	private final StudioTimelineRepository timelines;

	public StudioRepository(JdbcClient db, ObjectMapper json, StudioTimelineRepository timelines) {
		this.db = db;
		this.json = json;
		this.timelines = timelines;
	}

	public Optional<Studio.Job> find(UUID id, long owner) {
		return db.sql("""
				SELECT f.id, f.prompt, s.* FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
				WHERE f.id = :id AND f.user_id = :owner AND f.deleted_at IS NULL
				""").param("id", id.toString()).param("owner", owner).query(this::job).optional();
	}

	public boolean activeFlow(UUID id) {
		return db.sql("SELECT EXISTS (SELECT 1 FROM flow WHERE id = :id AND deleted_at IS NULL)")
				.param("id", id.toString()).query(Boolean.class).single();
	}

	@Transactional
	public ScriptRequest requestScript(UUID id, long owner, Studio.Selection selection, String provider) {
		var locked = db.sql("""
				SELECT ideas FROM flow WHERE id = :id AND user_id = :owner AND deleted_at IS NULL FOR UPDATE
				""").param("id", id.toString()).param("owner", owner)
				.query((row, n) -> matchesCard(selection, row.getString("ideas"), provider)).optional();
		if (locked.isEmpty()) return ScriptRequest.MISSING;
		if (!locked.get()) throw DomainException.conflict();
		var status = find(id, owner).orElseThrow().status();
		if (status != null && status != Studio.Status.SCRIPT_FAILED) return ScriptRequest.ALREADY_QUEUED;
		if (!reserveDailyRequest(owner)) return ScriptRequest.LIMIT_REACHED;
		db.sql("""
				INSERT INTO flow_studio (flow_id, status, selection, script_provider)
				VALUES (:id, 'SCRIPT_PENDING', :selection, :provider)
				ON DUPLICATE KEY UPDATE selection = :selection, script_provider = :provider, status = 'SCRIPT_PENDING',
				    provider_draft = NULL, script = NULL,
				    next_run = CURRENT_TIMESTAMP(6), error_code = NULL, lease_until = NULL, lease_token = NULL
				""").param("id", id.toString()).param("provider", provider)
				.param("selection", json.writeValueAsString(selection)).update();
		return ScriptRequest.QUEUED;
	}

	// Reserve a separate daily slot before the first uncached image generation for a storyboard.
	@Transactional
	public boolean reserveLocalImages(Studio.Job job) {
		var owner = db.sql("""
				SELECT f.user_id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.script_provider IN ('local', 'local-openai')
				  AND s.status = 'SCRIPT_PENDING' AND s.error_code = 'PHOTO_LOOKUP'
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6) FOR UPDATE
				""").param("id", job.id().toString()).param("token", job.leaseToken()).query(Long.class).optional();
		return owner.isPresent() && reserveDailyRequest(owner.get());
	}

	/** Authorize exactly the still-editable revision before an explicit, uncached alternative. */
	@Transactional
	public boolean reservePhotoChoice(Studio.Job job, long owner) {
		var current = db.sql("""
				SELECT f.user_id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL
				  AND s.script_provider IN ('local', 'local-openai') AND s.render_id IS NULL
				  AND s.status = :status AND s.script = CAST(:previous AS JSON) AND s.assets <=> CAST(:assets AS JSON)
				FOR UPDATE
				""").param("id", job.id().toString()).param("owner", owner).param("status", job.status().name())
				.param("previous", job.savedScript()).param("assets", job.savedAssets()).query(Long.class).optional();
		if (current.isEmpty()) throw DomainException.conflict();
		return reserveDailyRequest(owner);
	}

	public boolean reserveDailyRequest(long owner) {
		db.sql("""
				INSERT INTO studio_script_usage (owner_id, usage_day) VALUES (:owner, UTC_DATE())
				ON DUPLICATE KEY UPDATE request_count = request_count
				""").param("owner", owner).update();
		int counted = db.sql("""
				UPDATE studio_script_usage SET request_count = request_count + 1
				WHERE owner_id = :owner AND usage_day = UTC_DATE() AND request_count < :limit
				""").param("owner", owner).param("limit", DAILY_SCRIPT_LIMIT).update();
		return counted == 1;
	}

	// Recheck under the same row lock as the usage counter and queue insert.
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

	public boolean requestVideo(Studio.Job job, long owner, List<Studio.Asset> assets) {
		return updateRenderState(job, owner, Studio.Status.VIDEO_PENDING, job.selection(), job.audioUpload(), assets);
	}

	public List<Studio.Version> versions(UUID flow) {
		return db.sql("""
				SELECT * FROM studio_video_version WHERE flow_id = :flow ORDER BY created_at, id
				""").param("flow", flow.toString()).query(this::version).list();
	}

	public Optional<Studio.Version> findVersion(UUID flow, UUID version) {
		return db.sql("SELECT * FROM studio_video_version WHERE flow_id = :flow AND id = :id")
				.param("flow", flow.toString()).param("id", version.toString()).query(this::version).optional();
	}

	@Transactional
	public boolean requestReplacement(Studio.Job job, long owner, UUID requestId, Studio.Version base,
			List<Studio.Asset> assets, List<Integer> replaced) {
		UUID published = base.id() == null ? UUID.randomUUID() : base.id();
		boolean started = db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.status = 'VIDEO_PENDING', s.render_id = :render, s.published_render_id = :published,
				    s.replaced_segments = :replaced, s.selection = :selection, s.script = :script,
				    s.audio_upload = :audio, s.assets = :assets, s.next_run = CURRENT_TIMESTAMP(6),
				    s.error_code = NULL, s.lease_until = NULL, s.lease_token = NULL
				WHERE s.flow_id = :flow AND f.user_id = :owner AND f.deleted_at IS NULL
				  AND s.status = :status AND s.lease_token IS NULL
				  AND s.render_id <=> :oldRender AND s.published_render_id <=> :oldPublished
				  AND s.assets <=> CAST(:oldAssets AS JSON) AND s.script = CAST(:oldScript AS JSON)
				""").param("flow", job.id().toString()).param("owner", owner)
				.param("render", requestId.toString()).param("published", published.toString())
				.param("replaced", json.writeValueAsString(replaced)).param("status", job.status().name())
				.param("oldRender", id(job.renderId())).param("oldPublished", id(job.publishedRenderId()))
				.param("oldAssets", job.savedAssets()).param("oldScript", job.savedScript())
				.param("selection", json.writeValueAsString(base.selection())).param("script", json.writeValueAsString(base.script()))
				.param("audio", base.audioUpload()).param("assets", json.writeValueAsString(assets)).update() == 1;
		if (!started) return false;
		if (base.id() == null) {
			db.sql("""
					INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload)
					VALUES (:flow, :id, true, :selection, :script, :assets, :audio)
					""").param("flow", job.id().toString()).param("id", published.toString())
					.param("selection", job.savedSelection()).param("script", job.savedScript())
					.param("assets", json.writeValueAsString(job.assets())).param("audio", job.audioUpload()).update();
		}
		timelines.snapshot(job.id(), base.timelineKey(), requestId);
		return true;
	}

	public boolean publish(Studio.Job job, long owner, UUID version) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				  JOIN studio_video_version v ON v.flow_id = s.flow_id AND v.id = :version
				SET s.published_render_id = v.id
				WHERE s.flow_id = :flow AND f.user_id = :owner AND f.deleted_at IS NULL
				  AND s.published_render_id = :previous
				""").param("flow", job.id().toString()).param("owner", owner).param("version", version.toString())
				.param("previous", id(job.publishedRenderId())).update() == 1;
	}

	public boolean updateRenderState(Studio.Job job, long owner, Studio.Status status, Studio.Selection selection,
			String upload, List<Studio.Asset> assets) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.status = :nextStatus, s.assets = :assets, s.audio_upload = :upload, s.selection = :selection,
				    s.next_run = CURRENT_TIMESTAMP(6),
				    s.error_code = :phase, s.lease_until = NULL, s.lease_token = NULL
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL
				  AND s.status = :status AND s.audio_upload <=> :oldUpload
				  AND s.lease_token <=> :lease AND (:lease IS NULL OR s.lease_until >= CURRENT_TIMESTAMP(6))
				  AND s.script = CAST(:previous AS JSON) AND s.assets <=> CAST(:oldAssets AS JSON)
				  AND s.selection = CAST(:oldSelection AS JSON)
				""").param("id", job.id().toString()).param("owner", owner)
				.param("lease", job.leaseToken())
				.param("phase", status == Studio.Status.VIDEO_PENDING && job.localPipeline()
						&& assets.isEmpty() ? "LOCAL_COMPOSE" : null)
				.param("previous", job.savedScript()).param("oldAssets", job.savedAssets())
				.param("oldSelection", job.savedSelection())
				.param("selection", json.writeValueAsString(selection)).param("nextStatus", status.name())
				.param("status", job.status().name()).param("oldUpload", job.audioUpload()).param("upload", upload)
				.param("assets", assets.isEmpty() ? null : json.writeValueAsString(assets)).update() == 1;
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
            db.sql("UPDATE flow_studio SET previous_photo = ? WHERE flow_id = ?")
                    .params(json.writeValueAsString(previous), job.id().toString()).update();
        }
        return true;
    }

    public Optional<Studio.Photo> previousPhoto(Studio.Job job, int index) {
        var current = job.script().cuts().get(index).photo();
        if (current == null) return Optional.empty();
        return db.sql("SELECT previous_photo FROM flow_studio WHERE flow_id = ? AND previous_photo IS NOT NULL")
                .param(job.id().toString()).query(String.class).optional()
                .map(value -> json.readValue(value, PreviousPhoto.class))
                .filter(value -> value.index() == index && current.url().equals(value.current()))
                .map(PreviousPhoto::photo);
    }

    private boolean saveScript(Studio.Job job, long owner, Studio.Script script, Studio.Status next) {
		String phase = next == Studio.Status.SCRIPT_PENDING && job.localPipeline() ? "PHOTO_LOOKUP"
				: job.pendingImageDecision(script) ? job.errorCode() : null;
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
				SET s.script = :script, s.previous_photo = NULL, s.status = :next, s.assets = NULL, s.error_code = :phase,
				    s.next_run = CURRENT_TIMESTAMP(6), s.lease_until = NULL, s.lease_token = NULL
				WHERE s.flow_id = :id AND f.user_id = :owner AND f.deleted_at IS NULL AND s.status = :status
				  AND s.script = CAST(:previous AS JSON) AND s.assets <=> CAST(:assets AS JSON)
				""").param("script", json.writeValueAsString(script)).param("previous", job.savedScript())
				.param("assets", job.savedAssets()).param("next", next.name())
				.param("phase", phase)
				.param("id", job.id().toString()).param("owner", owner).param("status", job.status().name()).update() == 1;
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
		return db.sql("""
				SELECT f.user_id FROM flow_studio s JOIN flow f ON f.id = s.flow_id
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.status = 'VIDEO_PENDING'
				  AND s.error_code = 'LOCAL_COMPOSE' AND s.script_provider IN ('local', 'local-openai')
				  AND s.lease_token = :lease AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("id", job.id().toString()).param("lease", job.leaseToken()).query(Long.class).optional();
	}

	private static final String QUEUE_FILTER = """
			((:queue = 'provider' AND COALESCE(s.script_provider, '') NOT IN ('local', 'local-openai'))
			 OR (s.status = :queue AND s.script_provider IN ('local', 'local-openai') AND
				((s.status = 'SCRIPT_PENDING' AND s.script_provider = 'local-openai' AND s.script IS NULL
				  AND (s.error_code IS NULL OR s.error_code = 'SCRIPT_SUBMITTING'))
				 OR (s.status = 'SCRIPT_PENDING' AND s.script IS NOT NULL AND s.error_code IN ('PHOTO_LOOKUP', 'IMAGE_SUBMITTING'))
				 OR (s.status = 'VIDEO_PENDING' AND s.script IS NOT NULL AND s.error_code = 'LOCAL_COMPOSE'))))
			""";

	private Optional<Studio.Job> claim(Studio.Status localStatus) {
		var queue = localStatus == null ? "provider" : localStatus.name();
		var id = db.sql("""
				SELECT s.flow_id FROM flow_studio s JOIN flow f ON f.id = s.flow_id
				WHERE f.deleted_at IS NULL AND s.status IN ('SCRIPT_PENDING', 'VIDEO_PENDING')
				  AND %s
				  AND s.next_run <= CURRENT_TIMESTAMP(6)
				  AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
				ORDER BY s.next_run, s.flow_id LIMIT 1
				""".formatted(QUEUE_FILTER)).param("queue", queue).query(String.class).optional();
		if (id.isEmpty()) return Optional.empty();
		var token = UUID.randomUUID().toString();
		if (db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.lease_token = :token, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6),
				    INTERVAL (IF(s.error_code = 'LOCAL_COMPOSE', 25, 10)) MINUTE)
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.status IN ('SCRIPT_PENDING', 'VIDEO_PENDING')
				  AND %s
				  AND s.next_run <= CURRENT_TIMESTAMP(6)
				  AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
				""".formatted(QUEUE_FILTER)).param("queue", queue).param("token", token).param("id", id.get()).update() == 0) return Optional.empty();
		return db.sql("""
				SELECT f.id, f.prompt, s.* FROM flow_studio s JOIN flow f ON f.id = s.flow_id
				WHERE s.flow_id = :id AND s.lease_token = :token AND f.deleted_at IS NULL
				""").param("id", id.get()).param("token", token).query(this::job).optional();
	}

	public boolean checkpoint(Studio.Job job, List<Studio.Asset> assets) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.assets = :assets, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
				WHERE s.flow_id = :id AND f.deleted_at IS NULL
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("assets", json.writeValueAsString(assets)).param("id", job.id().toString())
				.param("token", job.leaseToken()).update() == 1;
	}

	public Studio.Script providerDraft(UUID id) {
		return db.sql("SELECT provider_draft FROM flow_studio WHERE flow_id = ? AND provider_draft IS NOT NULL")
				.param(id.toString()).query(String.class).optional()
				.map(value -> json.readValue(value, Studio.Script.class)).orElse(null);
	}

	public boolean checkpointScript(Studio.Job job, Studio.Script script) {
		return checkpointScript(job, script, null);
	}

	public boolean checkpointScript(Studio.Job job, Studio.Script script, String phase) {
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.provider_draft = IF(:initial AND s.provider_draft IS NULL, CAST(:script AS JSON), s.provider_draft),
				    s.script = :script, s.error_code = :phase,
				    s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.status = 'SCRIPT_PENDING'
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("initial", job.script() == null).param("phase", phase).param("script", json.writeValueAsString(script)).param("id", job.id().toString())
				.param("token", job.leaseToken()).update() == 1;
	}

	public boolean beginScriptSubmission(Studio.Job job) {
		var approved = db.sql("SELECT ideas FROM flow WHERE id = ? AND deleted_at IS NULL")
				.param(job.id().toString()).query((row, n) -> matchesCard(job.selection(), row.getString("ideas"), job.scriptProvider())).optional();
		if (!approved.orElse(false)) throw DomainException.conflict();
		return db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.error_code = 'SCRIPT_SUBMITTING'
				WHERE s.flow_id = :id AND f.deleted_at IS NULL AND s.status = 'SCRIPT_PENDING' AND s.script IS NULL
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				  AND (s.error_code IS NULL OR s.error_code <> 'SCRIPT_SUBMITTING')
				""").param("id", job.id().toString()).param("token", job.leaseToken()).update() == 1;
	}

	@Transactional
	public void finish(Studio.Job job, Studio.Status status, Studio.Script script, String error, int delaySeconds) {
		int updated = db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
				SET s.status = :status, s.script = COALESCE(:script, s.script), s.error_code = :error,
				    s.next_run = TIMESTAMPADD(SECOND, :delay, CURRENT_TIMESTAMP(6)),
				    s.lease_token = NULL, s.lease_until = NULL
				WHERE s.flow_id = :id AND f.deleted_at IS NULL
				  AND s.lease_token = :token AND s.lease_until >= CURRENT_TIMESTAMP(6)
				""").param("status", status.name()).param("script", script == null ? null : json.writeValueAsString(script))
				.param("error", error).param("delay", delaySeconds).param("id", job.id().toString())
				.param("token", job.leaseToken()).update();
		if (updated == 1 && status == Studio.Status.COMPLETE && job.renderId() != null) {
			db.sql("""
					INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload, replaced_segments)
					SELECT flow_id, render_id, false, selection, script, assets, audio_upload, replaced_segments
					FROM flow_studio WHERE flow_id = :flow AND render_id = :render
					""").param("flow", job.id().toString()).param("render", job.renderId().toString()).update();
		}
	}

	private Studio.Job job(ResultSet row, int rowNumber) throws SQLException {
		var status = row.getString("status");
		var selection = row.getString("selection");
		var script = row.getString("script");
		var assets = row.getString("assets");
		return new Studio.Job(UUID.fromString(row.getString("id")), row.getString("prompt"),
				status == null ? null : Studio.Status.valueOf(status),
				selection == null ? null : json.readValue(selection, Studio.Selection.class),
				script == null ? null : json.readValue(script, Studio.Script.class),
				assets == null ? List.of() : json.readValue(assets, ASSETS),
				row.getString("error_code"), row.getString("lease_token"), row.getString("audio_upload"), script, assets,
				row.getString("script_provider"), selection, uuid(row.getString("render_id")),
				uuid(row.getString("published_render_id")), segments(row.getString("replaced_segments")));
	}

	private List<Integer> segments(String saved) {
		return saved == null ? List.of() : json.readValue(saved, SEGMENTS);
	}

	private Studio.Version version(ResultSet row, int index) throws SQLException {
		return new Studio.Version(UUID.fromString(row.getString("id")), row.getBoolean("legacy"),
				json.readValue(row.getString("selection"), Studio.Selection.class),
				json.readValue(row.getString("script"), Studio.Script.class),
				json.readValue(row.getString("assets"), ASSETS), row.getString("audio_upload"),
				segments(row.getString("replaced_segments")));
	}

	private static UUID uuid(String saved) { return saved == null ? null : UUID.fromString(saved); }

	private static String id(UUID value) { return value == null ? null : value.toString(); }
}
