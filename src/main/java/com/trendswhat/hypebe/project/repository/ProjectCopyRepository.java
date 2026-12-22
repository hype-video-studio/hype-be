package com.trendswhat.hypebe.project.repository;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectCopyRepository {
	private final JdbcClient db;

	ProjectCopyRepository(JdbcClient db) {
		this.db = db;
	}

	private record Source(String table, String columns) {}
	private static final List<Source> CHILDREN = List.of(
			new Source("flow_studio","status,selection,script,assets,error_code,audio_upload,script_provider,render_id,published_render_id,replaced_segments,production"),
			new Source("studio_video_version","id,legacy,selection,script,assets,audio_upload,replaced_segments,created_at"),
			new Source("studio_audio_media","id,name,duration_frames,created_at"),
			new Source("studio_audio_edit","revision,keep_original,clips"),
			new Source("studio_visual_media","id,name,kind,duration_frames,created_at"),
			new Source("studio_picture_timeline","source_key,revision,clips,markers,captions,visuals"));

	public void copy(UUID sourceId, long owner, UUID id, String name) {
		String original = sourceId.toString();
		if (db.sql("SELECT id FROM flow WHERE id=? AND user_id=? AND deleted_at IS NULL FOR UPDATE")
				.params(original, owner).query(String.class).optional().isEmpty()) {
			throw DomainException.missing();
		}
		String status = db.sql("""
				SELECT IF(production_due IS NOT NULL, 'VIDEO_PENDING', status)
				FROM flow_studio WHERE flow_id=? FOR UPDATE
				""")
				.param(original).query(String.class).optional().orElse("");
		if (status.endsWith("_PENDING") || status.equals("VIDEO_UNCERTAIN")) {
			throw DomainException.conflict();
		}
		db.sql("""
				INSERT INTO flow(id,user_id,created_at,display_name,prompt,ideas,planning_thread)
				SELECT ?,user_id,CURRENT_TIMESTAMP(6),?,prompt,ideas,planning_thread FROM flow WHERE id=?
				""").params(id.toString(),name,original).update();
		// Table and column identifiers are constants; never interpolate a request field.
		for (var child : CHILDREN) {
			db.sql("INSERT INTO %1$s (flow_id,%2$s) SELECT ?,%2$s FROM %1$s WHERE flow_id=?"
					.formatted(child.table(),child.columns())).params(id.toString(),original).update();
		}
	}
}
