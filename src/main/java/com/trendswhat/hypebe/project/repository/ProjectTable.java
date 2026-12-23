package com.trendswhat.hypebe.project.repository;

import java.util.Locale;

// Only these identifiers can be interpolated by the copy and trash mappers.
enum ProjectTable {
	FLOW_STUDIO("status,selection,script,assets,error_code,audio_upload,script_provider,render_id,published_render_id,replaced_segments,production"),
	STUDIO_VIDEO_VERSION("id,legacy,selection,script,assets,audio_upload,replaced_segments,created_at"),
	STUDIO_AUDIO_MEDIA("id,name,duration_frames,created_at"),
	STUDIO_AUDIO_EDIT("revision,keep_original,clips"),
	STUDIO_VISUAL_MEDIA("id,name,kind,duration_frames,created_at"),
	STUDIO_PICTURE_TIMELINE("source_key,revision,clips,markers,captions,visuals"),
	STUDIO_EXPORT_HISTORY(null);

	final String table = name().toLowerCase(Locale.ROOT);
	final String columns;

	ProjectTable(String columns) {
		this.columns = columns;
	}
}
