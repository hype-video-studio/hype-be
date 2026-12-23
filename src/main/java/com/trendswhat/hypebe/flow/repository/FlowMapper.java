package com.trendswhat.hypebe.flow.repository;

import java.util.List;
import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface FlowMapper {

	record ProjectsRow(String id, String title, String status, Integer coverCutIndex, java.sql.Timestamp modifiedAt) {}

	record ReadRow(boolean planningBusy, String ideas, String planningThread, String prompt) {}

	@Insert("""
			INSERT INTO flow (id, prompt, user_id, created_at) VALUES (#{id}, #{prompt}, #{ownerId}, CURRENT_TIMESTAMP(6))
			""")
	int insert(String id, String prompt, long ownerId);

	@Insert("""
			INSERT INTO flow (id, prompt, user_id, created_at, create_request_id, create_prompt_hash)
			VALUES (#{id}, #{prompt}, #{ownerId}, CURRENT_TIMESTAMP(6), #{requestId}, UNHEX(SHA2(#{prompt}, 256)))
			ON DUPLICATE KEY UPDATE id = id
			""")
	void insertOnce(String id, String prompt, long ownerId, String requestId);

	@Select("""
			SELECT id FROM flow
			WHERE user_id = #{ownerId} AND create_request_id = #{requestId}
			  AND create_prompt_hash = UNHEX(SHA2(#{prompt}, 256)) AND deleted_at IS NULL
			FOR UPDATE
			""")
	Optional<String> findCreation(long ownerId, String requestId, String prompt);

	@Select("""
			SELECT * FROM (
			SELECT f.id,
			       LEFT(COALESCE(f.display_name, NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.script, '$.title')), ''),
			                     NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.selection, '$.title')), ''), f.prompt), 160) AS title,
			       s.status, f.prompt,
			       IFNULL(f.deleted_at, GREATEST(COALESCE(f.created_at, s.next_run, '1970-01-01'),
			         COALESCE(f.edited_at,'1970-01-01'), COALESCE(s.changed_at,'1970-01-01'))) AS modified_at,
			       (SELECT photo.cut_number - 1
			        FROM JSON_TABLE(COALESCE(s.script, JSON_OBJECT()), '$.cuts[*]' COLUMNS (
			             cut_number FOR ORDINALITY, url VARCHAR(2048) PATH '$.photo.url')) AS photo
			        WHERE photo.url IS NOT NULL AND photo.url <> ''
			        ORDER BY photo.cut_number LIMIT 1) AS cover_cut_index
			FROM flow f
			LEFT JOIN flow_studio s ON s.flow_id = f.id
			WHERE f.user_id = #{ownerId} AND (f.deleted_at IS NOT NULL) = #{trash}
			  AND (f.deleted_at IS NOT NULL OR s.status = 'COMPLETE')
			) library
			WHERE LOCATE(#{keyword}, title) > 0 OR LOCATE(#{keyword}, prompt) > 0
			ORDER BY modified_at DESC, id DESC
			LIMIT #{limit} OFFSET #{offset}
			""")
	List<ProjectsRow> projects(long ownerId, boolean trash, String keyword, int limit, long offset);

	@Select("""
			SELECT EXISTS(SELECT 1 FROM flow f JOIN flow_studio s ON s.flow_id = f.id
			  WHERE f.user_id = #{ownerId} AND f.deleted_at IS NULL AND s.status = 'VIDEO_PENDING')
			""")
	Boolean hasPendingVideo(long ownerId);

	@Update("""
			UPDATE flow SET display_name = #{name}, edited_at = CURRENT_TIMESTAMP(6) WHERE id = #{id} AND user_id = #{owner} AND deleted_at IS NULL
			""")
	int rename(String name, String id, long owner);

	@Update("""
			UPDATE flow SET deleted_at = NULL, edited_at = CURRENT_TIMESTAMP(6) WHERE id = #{id} AND user_id = #{owner} AND deleted_at IS NOT NULL
			""")
	int restore(String id, long owner);

	@Update("""
			UPDATE flow SET prompt = #{prompt}, ideas = NULL, planning_thread = NULL, edited_at = CURRENT_TIMESTAMP(6)
			WHERE id = #{id} AND user_id = #{owner} AND deleted_at IS NULL AND prompt = #{previous}
			  AND NOT EXISTS (SELECT 1 FROM flow_studio s WHERE s.flow_id = flow.id)
			""")
	int revise(String prompt, String id, long owner, String previous);

	@Select("""
			<script>
			SELECT prompt, ideas, planning_thread, COALESCE(planning_until &gt; CURRENT_TIMESTAMP(6), FALSE) AS planning_busy FROM flow WHERE id = #{id} AND user_id = #{ownerId} AND deleted_at IS NULL
			<if test="lock"> FOR UPDATE NOWAIT</if>
			</script>
			""")
	Optional<ReadRow> read(String id, long ownerId, boolean lock);

	@Select("""
			SELECT EXISTS (SELECT 1 FROM flow_studio WHERE flow_id = #{id})
			""")
	Boolean hasStudio(String id);

	@Update("""
			UPDATE flow SET planning_token=#{token}, planning_until=TIMESTAMPADD(MINUTE, 8, CURRENT_TIMESTAMP(6))
			WHERE id=#{id} AND user_id=#{owner}
			""")
	int claimPlanning(String token, String id, long owner);

	@Update("""
			UPDATE flow SET planning_token=NULL, planning_until=NULL WHERE id=#{id} AND planning_token=#{token}
			""")
	int releasePlanning(String id, String token);

	@Update("""
			UPDATE flow SET prompt = #{prompt}, ideas = #{ideas}, planning_thread = #{thread}, edited_at = CURRENT_TIMESTAMP(6),
				planning_token=NULL, planning_until=NULL
			WHERE id = #{id} AND user_id = #{owner} AND deleted_at IS NULL AND planning_token=#{token}
			AND NOT EXISTS (SELECT 1 FROM flow_studio WHERE flow_id=#{id})
			""")
	int saveThread(String prompt, String ideas, String thread, String id, long owner, String token);

	@Update("""
			UPDATE flow SET ideas = #{ideas} WHERE id = #{id} AND user_id = #{ownerId}
			""")
	int saveIdeas(String ideas, String id, long ownerId);
}
