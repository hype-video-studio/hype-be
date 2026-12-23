package com.trendswhat.hypebe.studio.repository;

import java.util.List;
import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface StudioMapper {

	String QUEUE_FILTER = """
			((#{queue} = 'provider' AND COALESCE(s.script_provider, '') NOT IN ('local', 'local-openai'))
			 OR (s.status = #{queue} AND s.script_provider IN ('local', 'local-openai') AND
				((s.status = 'SCRIPT_PENDING' AND s.script_provider = 'local-openai' AND s.script IS NULL
				  AND (s.error_code IS NULL OR s.error_code = 'SCRIPT_SUBMITTING'))
				 OR (s.status = 'SCRIPT_PENDING' AND s.script IS NOT NULL AND s.error_code IN ('PHOTO_LOOKUP', 'IMAGE_SUBMITTING'))
				 OR (s.status = 'VIDEO_PENDING' AND s.script IS NOT NULL AND s.error_code = 'LOCAL_COMPOSE'))))
			  AND s.next_run <= CURRENT_TIMESTAMP(6)
			  AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
			""";

	record JobRow(
			String status,
			String selection,
			String script,
			String assets,
			String id,
			String prompt,
			String errorCode,
			String leaseToken,
			String audioUpload,
			String scriptProvider,
			String renderId,
			String publishedRenderId,
			String replacedSegments) {}

	record IdeasRow(String id, String ideas) {}

	record VersionRow(
			String id,
			boolean legacy,
			String selection,
			String script,
			String assets,
			String audioUpload,
			String replacedSegments) {}

	@Select("""
			SELECT f.id, f.prompt, s.* FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
			WHERE f.id = #{id} AND f.user_id = #{owner} AND f.deleted_at IS NULL
			""")
	Optional<JobRow> find(String id, long owner);

	@Select("""
			SELECT EXISTS (SELECT 1 FROM flow WHERE id = #{id} AND deleted_at IS NULL)
			""")
	Boolean activeFlow(String id);

	@Select("""
			SELECT id, ideas FROM flow WHERE id = #{id} AND user_id = #{owner} AND deleted_at IS NULL FOR UPDATE
			""")
	Optional<IdeasRow> lockIdeas(String id, long owner);

	@Insert("""
			INSERT INTO flow_studio (flow_id, status, selection, script_provider)
			VALUES (#{id}, 'SCRIPT_PENDING', #{selection}, #{provider})
			ON DUPLICATE KEY UPDATE selection = #{selection}, script_provider = #{provider}, status = 'SCRIPT_PENDING',
			    provider_draft = NULL, script = NULL,
			    next_run = CURRENT_TIMESTAMP(6), error_code = NULL, lease_until = NULL, lease_token = NULL
			""")
	int requestScript(String id, String provider, String selection);

	@Select("""
			SELECT f.user_id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
			WHERE s.flow_id = #{id} AND f.user_id = #{owner} AND f.deleted_at IS NULL
			  AND s.script_provider IN ('local', 'local-openai') AND s.render_id IS NULL
			  AND s.status = #{status} AND s.script = CAST(#{previous} AS JSON) AND s.assets <=> CAST(#{assets} AS JSON)
			FOR UPDATE
			""")
	Optional<Long> requireEditablePhoto(String id, long owner, String status, String previous, String assets);

	@Select("""
			SELECT * FROM studio_video_version WHERE flow_id = #{flow} ORDER BY created_at, id
			""")
	List<VersionRow> versions(String flow);

	@Select("""
			SELECT * FROM studio_video_version WHERE flow_id = #{flow} AND id = #{id}
			""")
	Optional<VersionRow> findVersion(String flow, String id);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
			SET s.status = 'VIDEO_PENDING', s.render_id = #{render}, s.published_render_id = #{published},
			    s.replaced_segments = #{replaced}, s.selection = #{selection}, s.script = #{script},
			    s.audio_upload = #{audio}, s.assets = #{assets}, s.next_run = CURRENT_TIMESTAMP(6),
			    s.error_code = NULL, s.lease_until = NULL, s.lease_token = NULL
			WHERE s.flow_id = #{flow} AND f.user_id = #{owner} AND f.deleted_at IS NULL
			  AND s.status = #{status} AND s.lease_token IS NULL
			  AND s.render_id <=> #{oldRender} AND s.published_render_id <=> #{oldPublished}
			  AND s.assets <=> CAST(#{oldAssets} AS JSON) AND s.script = CAST(#{oldScript} AS JSON)
			""")
	int requestReplacement(
			String flow,
			long owner,
			String render,
			String published,
			String replaced,
			String status,
			String oldRender,
			String oldPublished,
			String oldAssets,
			String oldScript,
			String selection,
			String script,
			String audio,
			String assets);

	@Insert("""
			INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload)
			VALUES (#{flow}, #{id}, true, #{selection}, #{script}, #{assets}, #{audio})
			""")
	int saveOriginal(String flow, String id, String selection, String script, String assets, String audio);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
			  JOIN studio_video_version v ON v.flow_id = s.flow_id AND v.id = #{version}
			SET s.published_render_id = v.id
			WHERE s.flow_id = #{flow} AND f.user_id = #{owner} AND f.deleted_at IS NULL
			  AND s.published_render_id = #{previous}
			""")
	int publish(String flow, long owner, String version, String previous);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
			SET s.status = #{nextStatus}, s.assets = #{assets}, s.audio_upload = #{upload}, s.selection = #{selection},
			    s.next_run = CURRENT_TIMESTAMP(6),
			    s.error_code = #{phase}, s.lease_until = NULL, s.lease_token = NULL
			WHERE s.flow_id = #{id} AND f.user_id = #{owner} AND f.deleted_at IS NULL
			  AND s.status = #{status} AND s.audio_upload <=> #{oldUpload}
			  AND s.lease_token <=> #{lease} AND (#{lease} IS NULL OR s.lease_until >= CURRENT_TIMESTAMP(6))
			  AND s.script = CAST(#{previous} AS JSON) AND s.assets <=> CAST(#{oldAssets} AS JSON)
			  AND s.selection = CAST(#{oldSelection} AS JSON)
			""")
	int updateRenderState(
			String id,
			long owner,
			String lease,
			String phase,
			String previous,
			String oldAssets,
			String oldSelection,
			String selection,
			String nextStatus,
			String status,
			String oldUpload,
			String upload,
			String assets);

	@Update("""
			UPDATE flow_studio SET previous_photo = #{previous} WHERE flow_id = #{id}
			""")
	int replacePhoto(String previous, String id);

	@Select("""
			SELECT previous_photo FROM flow_studio WHERE flow_id = #{id} AND previous_photo IS NOT NULL
			""")
	Optional<String> previousPhoto(String id);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON s.flow_id = f.id
			SET s.script = #{script}, s.previous_photo = NULL, s.status = #{next}, s.assets = NULL, s.error_code = #{phase},
			    s.next_run = CURRENT_TIMESTAMP(6), s.lease_until = NULL, s.lease_token = NULL
			WHERE s.flow_id = #{id} AND f.user_id = #{owner} AND f.deleted_at IS NULL AND s.status = #{status}
			  AND s.script = CAST(#{previous} AS JSON) AND s.assets <=> CAST(#{assets} AS JSON)
			""")
	int saveScript(
			String script,
			String previous,
			String assets,
			String next,
			String phase,
			String id,
			long owner,
			String status);

	@Select("""
			SELECT f.user_id FROM flow_studio s JOIN flow f ON f.id = s.flow_id
			WHERE s.flow_id = #{id} AND f.deleted_at IS NULL AND s.status = 'VIDEO_PENDING'
			  AND s.error_code = 'LOCAL_COMPOSE' AND s.script_provider IN ('local', 'local-openai')
			  AND s.lease_token = #{lease} AND s.lease_until >= CURRENT_TIMESTAMP(6)
			""")
	Optional<Long> localVideoOwner(String id, String lease);

	@Select("""
			SELECT s.flow_id FROM flow_studio s JOIN flow f ON f.id = s.flow_id
			WHERE f.deleted_at IS NULL AND s.status IN ('SCRIPT_PENDING', 'VIDEO_PENDING')
			  AND
			""" + QUEUE_FILTER + """
			ORDER BY s.next_run, s.flow_id LIMIT 1
			""")
	Optional<String> nextJob(String queue);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
			SET s.lease_token = #{token}, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6),
			    INTERVAL (IF(s.error_code = 'LOCAL_COMPOSE', 25, 10)) MINUTE)
			WHERE s.flow_id = #{id} AND f.deleted_at IS NULL AND s.status IN ('SCRIPT_PENDING', 'VIDEO_PENDING')
			  AND
			""" + QUEUE_FILTER + """
			""")
	int acquireLease(String queue, String token, String id);

	@Select("""
			SELECT f.id, f.prompt, s.* FROM flow_studio s JOIN flow f ON f.id = s.flow_id
			WHERE s.flow_id = #{id} AND s.lease_token = #{token} AND f.deleted_at IS NULL
			""")
	Optional<JobRow> leasedJob(String id, String token);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
			SET s.assets = #{assets}, s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
			WHERE s.flow_id = #{id} AND f.deleted_at IS NULL
			  AND s.lease_token = #{token} AND s.lease_until >= CURRENT_TIMESTAMP(6)
			""")
	int checkpoint(String assets, String id, String token);

	@Select("""
			SELECT provider_draft FROM flow_studio WHERE flow_id = #{id} AND provider_draft IS NOT NULL
			""")
	Optional<String> providerDraft(String id);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
			SET s.provider_draft = IF(#{initial} AND s.provider_draft IS NULL, CAST(#{script} AS JSON), s.provider_draft),
			    s.script = #{script}, s.error_code = #{phase},
			    s.lease_until = DATE_ADD(CURRENT_TIMESTAMP(6), INTERVAL 10 MINUTE)
			WHERE s.flow_id = #{id} AND f.deleted_at IS NULL AND s.status = 'SCRIPT_PENDING'
			  AND s.lease_token = #{token} AND s.lease_until >= CURRENT_TIMESTAMP(6)
			""")
	int checkpointScript(boolean initial, String phase, String script, String id, String token);

	@Select("""
			SELECT id, ideas FROM flow WHERE id = #{id} AND deleted_at IS NULL
			""")
	Optional<IdeasRow> ideas(String id);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
			SET s.error_code = 'SCRIPT_SUBMITTING'
			WHERE s.flow_id = #{id} AND f.deleted_at IS NULL AND s.status = 'SCRIPT_PENDING' AND s.script IS NULL
			  AND s.lease_token = #{token} AND s.lease_until >= CURRENT_TIMESTAMP(6)
			  AND (s.error_code IS NULL OR s.error_code <> 'SCRIPT_SUBMITTING')
			""")
	int beginScriptSubmission(String id, String token);

	@Update("""
			UPDATE flow_studio s JOIN flow f ON f.id = s.flow_id
			SET s.status = #{status}, s.script = COALESCE(#{script}, s.script), s.error_code = #{error},
			    s.next_run = TIMESTAMPADD(SECOND, #{delay}, CURRENT_TIMESTAMP(6)),
			    s.lease_token = NULL, s.lease_until = NULL
			WHERE s.flow_id = #{id} AND f.deleted_at IS NULL
			  AND s.lease_token = #{token} AND s.lease_until >= CURRENT_TIMESTAMP(6)
			""")
	int finish(String status, String script, String error, int delay, String id, String token);

	@Select("""
			SELECT user_id FROM flow WHERE id = #{id}
			""")
	Long owner(String id);

	@Insert("""
			INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload, replaced_segments)
			SELECT flow_id, render_id, false, selection, script, assets, audio_upload, replaced_segments
			FROM flow_studio WHERE flow_id = #{flow} AND render_id = #{render}
			""")
	int publishRender(String flow, String render);
}
