package com.trendswhat.hypebe.editor.repository;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface EditRequestUsageMapper {

	@Insert("""
			INSERT INTO studio_edit_request (owner_id, request_id) VALUES (#{owner}, #{requestId})
			""")
	int reserve(long owner, String requestId);
}
