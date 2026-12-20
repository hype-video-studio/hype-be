package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/flows/trash")
class ProjectTrashController {
	record Selection(@NotEmpty List<@NotNull UUID> ids) {}
	record Approval(@AssertTrue boolean confirmed, @NotNull @Pattern(regexp = "[0-9a-f]{64}") String revision) {}
	record Result(int count, int mediaCleanupFailed) {}

	private final Users users;
	private final ProjectTrash trash;
	private final StudioFiles files;

	ProjectTrashController(Users users, ProjectTrash trash, StudioFiles files) {
		this.users = users;
		this.trash = trash;
		this.files = files;
	}

	@PostMapping(value = "/move", consumes = MediaType.APPLICATION_JSON_VALUE)
	Result move(@Valid @RequestBody Selection selection, @AuthenticationPrincipal OidcUser user) {
		trash.move(users.idForSubject(user.getSubject()), selection.ids());
		return new Result(selection.ids().size(), 0);
	}

	@GetMapping("/preview")
	ResponseEntity<ProjectTrash.Preview> preview(@AuthenticationPrincipal OidcUser user) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trash.preview(users.idForSubject(user.getSubject())));
	}

	@PostMapping(value = "/empty", consumes = MediaType.APPLICATION_JSON_VALUE)
	Result empty(@Valid @RequestBody Approval approval, @AuthenticationPrincipal OidcUser user) {
		// The transactional service has committed before any media can be removed.
		var removed = trash.empty(users.idForSubject(user.getSubject()), approval.revision());
		int failures = 0;
		for (var id : removed) {
			try {
				files.purgeProject(id);
			} catch (IOException | SecurityException failure) {
				failures++;
				LoggerFactory.getLogger(ProjectTrashController.class).warn("Could not remove media for deleted project {}", id);
			}
		}
		return new Result(removed.size(), failures);
	}
}
