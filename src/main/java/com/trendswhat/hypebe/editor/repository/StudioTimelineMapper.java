package com.trendswhat.hypebe.editor.repository;

import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StudioTimelineMapper extends EditorProjectsMapper {

	record ArrangementRow(String captions, String clips, long revision, String markers, String visuals) {}

	@Select("""
			SELECT revision, clips, markers, captions, visuals FROM studio_picture_timeline WHERE flow_id = #{flow} AND source_key = #{source}
			""")
	Optional<ArrangementRow> arrangement(String flow, String source);

	@Insert("""
			INSERT INTO studio_picture_timeline (flow_id, source_key, revision, clips, markers, captions, visuals)
			SELECT flow_id, #{version}, 1, clips, markers, captions, visuals
			FROM studio_picture_timeline WHERE flow_id = #{flow} AND source_key = #{source}
			ON DUPLICATE KEY UPDATE source_key = #{version}
			""")
	int snapshot(String flow, String source, String version);

	@Insert("""
			INSERT INTO studio_picture_timeline (flow_id, source_key, revision, clips, markers, captions, visuals)
			VALUES (#{flow}, #{source}, #{revision}, #{clips}, #{markers}, #{captions}, #{visuals})
			ON DUPLICATE KEY UPDATE revision = #{revision}, clips = #{clips}, markers = #{markers}, captions = #{captions}, visuals = #{visuals}
			""")
	int save(
			String flow,
			String source,
			long revision,
			String clips,
			String markers,
			String captions,
			String visuals);
}
