package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StudioAudioMapper extends EditorProjectsMapper {

	record MediaRow(String id, String name, int durationFrames) {}

	record ArrangementRow(long revision, boolean keepOriginal, String clips) {}

	@Select("""
			SELECT id, name, duration_frames FROM studio_audio_media WHERE flow_id = #{flow} ORDER BY created_at, id
			""")
	List<MediaRow> media(String flow);

	@Select("""
			SELECT revision, keep_original, clips FROM studio_audio_edit WHERE flow_id = #{flow}
			""")
	Optional<ArrangementRow> arrangement(String flow);

	@Select("""
			SELECT COUNT(*) FROM studio_audio_media WHERE flow_id = #{flow}
			""")
	Integer countMedia(String flow);

	@Insert("""
			INSERT INTO studio_audio_media (flow_id, id, name, duration_frames) VALUES (#{flow}, #{id}, #{name}, #{duration})
			""")
	int add(String flow, String id, String name, int duration);

	@Insert("""
			INSERT INTO studio_audio_edit (flow_id, revision, keep_original, clips) VALUES (#{flow}, #{revision}, #{keep}, #{clips})
			ON DUPLICATE KEY UPDATE revision = #{revision}, keep_original = #{keep}, clips = #{clips}
			""")
	int save(String flow, long revision, boolean keep, String clips);
}
