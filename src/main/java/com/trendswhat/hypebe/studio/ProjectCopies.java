package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ProjectCopyController {
	record Name(@NotBlank @Size(max=100) String name, @Size(min=64,max=64) String exportRevision,
			@Size(min=64,max=64) String storyboardRevision) {}
	record Copy(UUID id) {}
	private final Users users;
	private final ProjectCopies copies;
	private final Optional<LocalExportHistory> history;
	private final Optional<LocalProjects> local;

	ProjectCopyController(Users users, ProjectCopies copies, Optional<LocalExportHistory> history, Optional<LocalProjects> local) {
		this.local = local;
		this.users = users;
		this.copies = copies;
		this.history = history;
	}

	@PostMapping(value = "/api/flows/{id}/copies", consumes = MediaType.APPLICATION_JSON_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	Copy create(@PathVariable UUID id, @AuthenticationPrincipal OidcUser user, @Valid @RequestBody Name body) {
		long owner = users.idForSubject(user.getSubject());
		if (body.storyboardRevision() != null) {
			if (body.exportRevision() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			return new Copy(local.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND))
					.copyStoryboard(id, owner, body.name().strip(), body.storyboardRevision()));
		}
		if (body.exportRevision() == null) return new Copy(copies.create(id, owner, body.name().strip()));
		return new Copy(history.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND))
				.restore(id, owner, body.exportRevision(), body.name().strip()));
	}
}

@Service
class ProjectCopies {
	private final JdbcClient db;
	private final StudioFiles files;

	ProjectCopies(JdbcClient db, StudioFiles files) {
		this.db = db;
		this.files = files;
	}

	private record Source(String table, String columns) {}
	private static final List<Source> CHILDREN = List.of(
			new Source("flow_studio","status,selection,script,assets,error_code,audio_upload,script_provider,render_id,published_render_id,replaced_segments"),
			new Source("studio_video_version","id,legacy,selection,script,assets,audio_upload,replaced_segments,created_at"),
			new Source("studio_audio_media","id,name,duration_frames,created_at"),
			new Source("studio_audio_edit","revision,keep_original,clips"),
			new Source("studio_visual_media","id,name,kind,duration_frames,created_at"),
			new Source("studio_picture_timeline","source_key,revision,clips,markers,captions,visuals"));

	@Transactional
	UUID create(UUID sourceId, long owner, String name) {
		String original = sourceId.toString();
		UUID id = UUID.randomUUID();
		if (db.sql("SELECT id FROM flow WHERE id=? AND user_id=? AND deleted_at IS NULL FOR UPDATE")
				.params(original, owner).query(String.class).optional().isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		String status = db.sql("SELECT status FROM flow_studio WHERE flow_id=? FOR UPDATE")
				.param(original).query(String.class).optional().orElse("");
		if (status.endsWith("_PENDING") || status.equals("VIDEO_UNCERTAIN")) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		db.sql("""
				INSERT INTO flow(id,user_id,created_at,display_name,prompt,ideas)
				SELECT ?,user_id,CURRENT_TIMESTAMP(6),?,prompt,ideas FROM flow WHERE id=?
				""").params(id.toString(),name,original).update();
		// Table and column identifiers are constants; never interpolate a request field.
		for (var child : CHILDREN) {
			db.sql("INSERT INTO %1$s (flow_id,%2$s) SELECT ?,%2$s FROM %1$s WHERE flow_id=?"
					.formatted(child.table(),child.columns())).params(id.toString(),original).update();
		}
		try {
			files.copyProject(sourceId,id);
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE);
		}
		return id;
	}
}
