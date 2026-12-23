package com.trendswhat.hypebe.generation.repository;

import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ExternalVideoMapper {

	record LatestRow(
			String phase,
			boolean stale,
			String id,
			String snapshot,
			long revision,
			int positionIdx,
			String ticket,
			String errorCode,
			boolean attached) {}

	@Select("""
			SELECT v.*, TIMESTAMPDIFF(SECOND, v.touched_at, CURRENT_TIMESTAMP(6)) > IF(v.phase = 'COMPOSING', 1500, 240) AS stale,
			       EXISTS (SELECT 1 FROM studio_video_version r WHERE r.flow_id = v.source_id AND r.id = v.id) AS attached
			FROM studio_external_video v JOIN flow f ON v.source_id = f.id
			WHERE v.source_id = #{source} AND f.user_id = #{owner} AND f.deleted_at IS NULL
			ORDER BY v.sequence_id DESC LIMIT 1
			""")
	Optional<LatestRow> latest(String source, long owner);

	@Insert("""
			INSERT INTO studio_external_video (id, source_id, request_id, snapshot, phase)
			VALUES (#{id}, #{source}, #{requestId}, #{approval}, 'READY')
			""")
	int insert(String id, String source, String requestId, String approval);

	@Update("""
			UPDATE studio_external_video v JOIN flow f ON f.id = v.source_id
			SET v.phase = #{phase}, v.position_idx = #{position}, v.ticket = #{ticket}, v.error_code = #{error},
				v.revision = v.revision + 1, v.touched_at = CURRENT_TIMESTAMP(6)
			WHERE v.id = #{id} AND f.user_id = #{owner} AND f.deleted_at IS NULL AND v.revision = #{revision}
			""")
	int move(
			String phase,
			int position,
			String ticket,
			String error,
			String id,
			long owner,
			long revision);
}
