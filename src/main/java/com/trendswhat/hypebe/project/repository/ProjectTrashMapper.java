package com.trendswhat.hypebe.project.repository;

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ProjectTrashMapper {

	String BUSY = """
			(COALESCE(s.status IN ('SCRIPT_PENDING','VIDEO_PENDING','VIDEO_UNCERTAIN'), FALSE)
			 OR COALESCE(f.planning_until &gt; CURRENT_TIMESTAMP(6), FALSE)
			 OR s.production_due IS NOT NULL
			 OR COALESCE(s.lease_until &gt; CURRENT_TIMESTAMP(6), FALSE)
			 OR EXISTS (SELECT 1 FROM studio_external_video v WHERE v.source_id = f.id
			            AND v.phase NOT IN ('COMPLETE','FAILED','CLOSED')))
			""";

	record ReadRow(String id, String title, java.sql.Timestamp deletedAt, boolean busy) {}

	@Select("""
			<script>
			SELECT f.id FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
			WHERE f.user_id = #{owner} AND f.deleted_at IS NULL AND f.id IN (<foreach collection="ids" item="item" separator=",">#{item}</foreach>) AND NOT
			""" + BUSY + """
			  FOR UPDATE
			</script>
			""")
	List<String> eligible(long owner, List<String> ids);

	@Update("""
			<script>
			UPDATE flow SET deleted_at = CURRENT_TIMESTAMP(6)
			WHERE user_id = #{owner} AND deleted_at IS NULL AND id IN (<foreach collection="ids" item="item" separator=",">#{item}</foreach>)
			</script>
			""")
	int moveBatch(long owner, List<String> ids);

	@Update("""
			<script>
			UPDATE users SET pending_video = NULL WHERE id = #{owner} AND pending_video IN (<foreach collection="ids" item="item" separator=",">#{item}</foreach>)
			</script>
			""")
	int clearPending(long owner, List<String> ids);

	@Select("""
			<script>
			SELECT f.id, f.deleted_at,
			       LEFT(COALESCE(f.display_name, NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.script, '$.title')), ''),
			            NULLIF(JSON_UNQUOTE(JSON_EXTRACT(s.selection, '$.title')), ''), f.prompt), 160) AS title,
			""" + BUSY + """
			 AS busy FROM flow f LEFT JOIN flow_studio s ON s.flow_id = f.id
			WHERE f.user_id = #{owner} AND f.deleted_at IS NOT NULL
			ORDER BY f.deleted_at DESC, f.id DESC
			<if test="lock"> FOR UPDATE</if>
			</script>
			""")
	List<ReadRow> read(long owner, boolean lock);

	@Delete("""
			<script>
			DELETE FROM studio_external_video WHERE source_id IN (<foreach collection="ids" item="item" separator=",">#{item}</foreach>)
			</script>
			""")
	int deleteExternal(List<String> ids);

	@Delete("""
			<script>
			DELETE FROM ${child.table} WHERE flow_id IN (<foreach collection="ids" item="item" separator=",">#{item}</foreach>)
			</script>
			""")
	int deleteChildren(ProjectTable child, List<String> ids);

	@Delete("""
			<script>
			DELETE FROM flow WHERE user_id = #{owner} AND deleted_at IS NOT NULL AND id IN (<foreach collection="ids" item="item" separator=",">#{item}</foreach>)
			</script>
			""")
	int deleteBatch(long owner, List<String> ids);
}
