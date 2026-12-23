package com.trendswhat.hypebe.studio.repository;

import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface RenditionMapper {

	@Select("""
			SELECT f.id FROM flow f JOIN flow_studio s ON f.id = s.flow_id
			WHERE f.id = #{source} AND f.user_id = #{owner} AND f.deleted_at IS NULL FOR UPDATE
			""")
	Optional<String> lock(String source, long owner);

	@Insert("""
			INSERT INTO studio_video_version (flow_id, id, legacy, selection, script, assets, audio_upload)
			VALUES (#{flow}, #{id}, #{legacy}, #{selection}, #{script}, #{assets}, #{audio})
			""")
	int insert(
			String flow,
			String id,
			boolean legacy,
			String selection,
			String script,
			String assets,
			String audio);

	@Update("""
			UPDATE flow_studio SET status = 'COMPLETE', published_render_id = #{id}, error_code = NULL,
			    changed_at = CURRENT_TIMESTAMP(6)
			WHERE flow_id = #{flow}
			""")
	int complete(String id, String flow);

	@Update("""
			UPDATE flow_studio SET published_render_id = #{selected} WHERE flow_id = #{flow}
			""")
	int publishOriginal(String selected, String flow);
}
