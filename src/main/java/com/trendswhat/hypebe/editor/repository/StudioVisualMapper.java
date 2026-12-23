package com.trendswhat.hypebe.editor.repository;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StudioVisualMapper extends EditorProjectsMapper {

	record AssetsRow(String id, String name, String kind, int durationFrames) {}

	@Select("""
			SELECT id, name, kind, duration_frames FROM studio_visual_media WHERE flow_id = #{flow} ORDER BY created_at, id
			""")
	List<AssetsRow> assets(String flow);

	@Select("""
			SELECT COUNT(*) FROM studio_visual_media WHERE flow_id = #{flow}
			""")
	Integer countAssets(String flow);

	@Insert("""
			INSERT INTO studio_visual_media (flow_id, id, name, kind, duration_frames)
			VALUES (#{flow}, #{id}, #{name}, #{kind}, #{duration})
			""")
	int add(String flow, String id, String name, String kind, int duration);
}
