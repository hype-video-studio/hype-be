package com.trendswhat.hypebe.project.repository;

import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ProjectCopyMapper {

	@Select("""
			SELECT id FROM flow WHERE id=#{original} AND user_id=#{owner} AND deleted_at IS NULL FOR UPDATE
			""")
	Optional<String> lockSource(String original, long owner);

	@Select("""
			SELECT IF(production_due IS NOT NULL, 'VIDEO_PENDING', status)
			FROM flow_studio WHERE flow_id=#{original} FOR UPDATE
			""")
	Optional<String> lockStatus(String original);

	@Insert("""
			INSERT INTO flow(id,user_id,created_at,display_name,prompt,ideas,planning_thread)
			SELECT #{id},user_id,CURRENT_TIMESTAMP(6),#{name},prompt,ideas,planning_thread FROM flow WHERE id=#{original}
			""")
	int copy(String id, String name, String original);

	@Insert("""
			INSERT INTO ${child.table} (flow_id,${child.columns}) SELECT #{id},${child.columns} FROM ${child.table} WHERE flow_id=#{original}
			""")
	int copyChildren(ProjectTable child, String id, String original);
}
