package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.trendswhat.hypebe.auth.repository.Users;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalProjectController {
	private final Users users;
	private final LocalMovie movie;
	private final StudioFiles files;
	private final StudioTranscodeSlots slots;
	private final LocalProjects projects;

	LocalProjectController(Users users, LocalMovie movie, StudioFiles files, StudioTranscodeSlots slots, LocalProjects projects) {
		this.users = users;
		this.movie = movie;
		this.files = files;
		this.slots = slots;
		this.projects = projects;
	}

	record Created(UUID id) {}

	@PostMapping(value = "/api/flows/local-project", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, headers = "X-Hype-Import=1")
	ResponseEntity<?> create(@RequestParam @NotBlank @Size(max = 100) String title, @RequestParam boolean sample,
			@RequestParam(defaultValue = "false") boolean keepSound,
			@RequestParam(defaultValue = "false") boolean fileCaptions,
			@RequestParam(required = false, name = "files") List<MultipartFile> uploads, @AuthenticationPrincipal OidcUser user)
			throws IOException {
		long owner = users.idForSubject(user.getSubject());
		var sources = uploads == null ? List.<MultipartFile>of() : uploads;
		if (sample != sources.isEmpty() || sources.size() > Studio.MAX_CUTS) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		if (sources.stream().mapToLong(MultipartFile::getSize).sum() > 120_000_000)
			throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
		var inputs = sources.stream().map(Input::validate).toList();
		var id = UUID.randomUUID();
		var folder = files.video(id).getParent();
		if (!sample && !slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		boolean created = false, saved = false;
		var media = new ArrayList<StudioVisual.Asset>();
		try {
			Files.createDirectories(folder.getParent());
			Files.createDirectory(folder);
			created = true;
			var script = sample ? movie.sample(id, title.strip()) : importMedia(id, title.strip(), inputs, media, keepSound, fileCaptions);
			projects.create(id, owner, script, media);
			saved = true;
			return ResponseEntity.status(HttpStatus.CREATED).body(new Created(id));
		} catch (IOException error) {
			var reason = media.size() < inputs.size() ? (media.size() + 1) + "번째 파일을 읽지 못했어요. 원본을 확인하거나 다른 파일로 바꿔 주세요."
					: "30초 영상 준비에 실패했어요. 저장 공간을 확인하고 다시 시도해 주세요.";
			return ResponseEntity.unprocessableContent().body(ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, reason));
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			if (!sample) slots.release();
			if (created && !saved) StudioFiles.clear(folder);
		}
	}

	record Input(MultipartFile file, String name, StudioVisual.Kind kind) {
		static Input validate(MultipartFile file) {
			String original = file.getOriginalFilename();
			if (original == null || file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			String name = original.replace('\\', '/').replaceAll("[\\p{Cntrl}]", "").strip();
			name = name.substring(name.lastIndexOf('/') + 1);
			if (name.length() > 140 || name.lastIndexOf('.') < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
			var kind = switch (name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT)) {
				case ".mp4" -> StudioVisual.Kind.VIDEO;
				case ".jpg", ".jpeg", ".png" -> StudioVisual.Kind.PHOTO;
				default -> throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
			};
			if (file.getSize() > (kind == StudioVisual.Kind.PHOTO ? StudioFiles.MAX_PHOTO_BYTES : StudioVisual.MAX_VIDEO_BYTES))
				throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
			return new Input(file, name, kind);
		}
	}

	private Studio.Script importMedia(UUID id, String title, List<Input> sources, List<StudioVisual.Asset> media,
			boolean keepSound, boolean fileCaptions) throws IOException, InterruptedException {
		Path work = keepSound ? Files.createTempDirectory(files.video(id).getParent(), "location-") : null;
		try {
			return compose(id, title, sources, media, work, fileCaptions);
		} finally {
			if (work != null) StudioFiles.clear(work);
		}
	}

	private Studio.Script compose(UUID id, String title, List<Input> sources, List<StudioVisual.Asset> media, Path work,
			boolean fileCaptions) throws IOException, InterruptedException {
		var marks = LocalMovie.boundaries(sources.size());
		var grid = EditorResolution.HD;
		var shots = new ArrayList<LocalMovie.Shot>();
		var cuts = new ArrayList<Studio.Cut>();
		for (int i = 0; i < sources.size(); i++) {
			var input = sources.get(i);
			StudioVisual.Asset asset;
			boolean video = input.kind() == StudioVisual.Kind.VIDEO;
			var sound = work != null && video ? work.resolve("clip-" + i + ".wav") : null;
			try (var in = input.file().getInputStream()) {
				var prepared = files.prepareVisual(id, input.name(), input.kind(), in, sound);
				asset = prepared.asset();
				if (prepared.grid() == EditorResolution.FHD) grid = EditorResolution.FHD;
			}
			boolean hasSound = sound != null && Files.isRegularFile(sound);
			shots.add(new LocalMovie.Shot(files.editorVisual(id, asset), video, marks.get(i + 1) - marks.get(i),
					null, hasSound ? sound : null));
			var photo = movie.cover(id, files.editorVisualThumbnail(id, asset));
			var label = asset.name().substring(0, asset.name().lastIndexOf('.')).strip();
			if (label.isEmpty()) label = "장면 " + (i + 1);
			label = label.substring(0, label.offsetByCodePoints(0, Math.min(label.codePointCount(0, label.length()), 48)));
			cuts.add(new Studio.Cut(label, "내 미디어", asset.name(), video ? "원본 영상 재생" : "천천히 확대", null, photo,
					marks.get(i), marks.get(i + 1), false, null, hasSound ? true : null));
			media.add(asset);
		}
		movie.compose(id, shots, false, null, grid);
		return new Studio.Script(title, null, cuts, null, fileCaptions);
	}
}
