package com.trendswhat.hypebe.editor.repository;

import java.util.Optional;

import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface EditorProjectsMapper {

	@Select("""
			SELECT id FROM flow WHERE id = #{flow} AND user_id = #{owner} AND deleted_at IS NULL FOR UPDATE
			""")
	Optional<String> lockOwned(String flow, long owner);

	@Update("""
			UPDATE flow SET edited_at = CURRENT_TIMESTAMP(6) WHERE id = #{flow}
			""")
	int markEdited(String flow);
}
