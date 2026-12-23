package com.trendswhat.hypebe.editor.repository;

import java.util.List;
import java.util.Optional;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ExportHistoryMapper {

	record ListRow(String snapshot, String id, long stamp) {}

	@Insert("""
			INSERT INTO studio_export_history (flow_id,id,snapshot)
			SELECT id,#{id},#{data} FROM flow WHERE id=#{flow} AND user_id=#{owner} AND deleted_at IS NULL
			ON DUPLICATE KEY UPDATE saved_at=CURRENT_TIMESTAMP(6)
			""")
	int remember(String flow, long owner, String id, String data);

	@Select("""
			SELECT id, UNIX_TIMESTAMP(saved_at)*1000 AS stamp, snapshot
			FROM studio_export_history WHERE flow_id=#{flow} ORDER BY saved_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}
			""")
	List<ListRow> list(String flow, int limit, long offset);

	@Select("""
			SELECT h.snapshot FROM studio_export_history h JOIN flow f ON f.id=h.flow_id
			WHERE h.flow_id=#{flow} AND h.id=#{id} AND f.user_id=#{owner} AND f.deleted_at IS NULL
			""")
	Optional<String> load(String flow, String id, long owner);
}
