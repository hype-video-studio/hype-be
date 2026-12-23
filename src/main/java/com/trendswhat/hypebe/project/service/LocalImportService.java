package com.trendswhat.hypebe.project.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.service.EditorVisuals;
import com.trendswhat.hypebe.project.dto.LocalProjectDtos.Input;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.service.LocalMovie;
import com.trendswhat.hypebe.studio.service.MediaProcess;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalImportService {
	private final LocalMovie movie;
	private final StudioFiles files;
	private final StudioTranscodeSlots slots;
	private final LocalProjects projects;

	LocalImportService(LocalMovie movie, StudioFiles files, StudioTranscodeSlots slots, LocalProjects projects) {
		this.movie = movie;
		this.files = files;
		this.slots = slots;
		this.projects = projects;
	}

	public UUID create(long owner, String title, boolean sample, boolean keepSound, boolean fileCaptions,
			List<MultipartFile> uploads) throws IOException {
		var sources = uploads == null ? List.<MultipartFile>of() : uploads;
		if (sample != sources.isEmpty() || sources.size() > Studio.MAX_CUTS) throw DomainException.invalid();
		if (sources.stream().mapToLong(MultipartFile::getSize).sum() > 120_000_000)
			throw new DomainException(DomainException.Reason.MEDIA_TOO_LARGE);
		var inputs = sources.stream().map(Input::validate).toList();
		var id = UUID.randomUUID();
		var folder = files.video(id).getParent();
		boolean created = false, saved = false;
		var media = new ArrayList<StudioVisual.Asset>();
		try (var permit = sample ? null : slots.acquire()) {
			Files.createDirectories(folder.getParent());
			Files.createDirectory(folder);
			created = true;
			var script = sample ? movie.sample(id, title.strip()) : importMedia(id, title.strip(), inputs, media, keepSound, fileCaptions);
			projects.create(id, owner, script, media);
			saved = true;
			return id;
		} catch (IOException error) {
			var reason = media.size() < inputs.size() ? (media.size() + 1) + "번째 파일을 읽지 못했어요. 원본을 확인하거나 다른 파일로 바꿔 주세요."
					: "30초 영상 준비에 실패했어요. 저장 공간을 확인하고 다시 시도해 주세요.";
			throw new ImportFailure(reason, error);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		} finally {
			if (created && !saved) MediaProcess.clear(folder);
		}
	}

	public static final class ImportFailure extends RuntimeException {
		ImportFailure(String message, IOException cause) {
			super(message, cause);
		}
	}

	private Studio.Script importMedia(UUID id, String title, List<Input> sources, List<StudioVisual.Asset> media,
			boolean keepSound, boolean fileCaptions) throws IOException, InterruptedException {
		Path work = keepSound ? Files.createTempDirectory(files.video(id).getParent(), "location-") : null;
		try {
			return compose(id, title, sources, media, work, fileCaptions);
		} finally {
			if (work != null) MediaProcess.clear(work);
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
				var prepared = EditorVisuals.prepare(files, id, input.name(), input.kind(), in, sound);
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
		movie.compose(id, shots, null, grid);
		return new Studio.Script(title, null, cuts, null, fileCaptions);
	}
}
