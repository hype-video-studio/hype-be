package com.trendswhat.hypebe.project.repository;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface LocalProjectMapper {

	@Insert("""
			INSERT INTO flow_studio (flow_id, status, selection, script, assets, script_provider, changed_at)
			VALUES (#{id}, 'COMPLETE', #{selection}, #{script}, JSON_ARRAY(), 'local', CURRENT_TIMESTAMP(6))
			""")
	int insert(String id, String selection, String script);

	@Insert("""
			INSERT INTO flow(id, user_id, created_at, display_name, prompt, ideas)
			SELECT #{id}, user_id, CURRENT_TIMESTAMP(6), #{name}, prompt, ideas FROM flow WHERE id = #{source}
			""")
	int copyStoryboard(String id, String name, String source);

	@Insert("""
			INSERT INTO flow_studio(flow_id, status, selection, script, audio_upload, script_provider, changed_at)
			VALUES (#{id}, 'REVIEW', #{selection}, #{script}, #{upload}, 'local', CURRENT_TIMESTAMP(6))
			""")
	int insertStoryboard(String id, String selection, String script, String upload);
}
