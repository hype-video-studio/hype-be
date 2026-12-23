package com.trendswhat.hypebe.studio.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.EditorResolution;
import com.trendswhat.hypebe.project.service.LocalProjects;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Resolve storyboard photos and render the approved local video. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
public class LocalStoryboards {
	private final LocalArtwork artwork;
	private final LocalMovie movie;
	private final StudioFiles files;
	private final StudioTranscodeSlots slots;
	private final LocalProjects projects;
	private final LocalRenditions renditions;
	private final LocalMusic music;

	LocalStoryboards(LocalArtwork artwork, LocalMovie movie, StudioFiles files, StudioTranscodeSlots slots,
			LocalProjects projects, LocalRenditions renditions, LocalMusic music) {
		this.renditions = renditions;
		this.music = music;
		this.artwork = artwork;
		this.movie = movie;
		this.files = files;
		this.slots = slots;
		this.projects = projects;
	}

	Studio.Job source(Studio.Job job) { return renditions.source(job); }

	public boolean instrumentalAvailable() { return music.installed(); }

	private static String limit(String value, int max) {
		if (value.length() <= max) return value;
		return value.substring(0, Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max);
	}

	public Studio.Script resolve(UUID id, Studio.Script script) {
		try {
			return artwork.complete(id, script);
		} catch (IOException error) {
			throw new DomainException(DomainException.Reason.PROCESSING_FAILED, "Cannot prepare project images", error);
		}
	}

	public boolean lookupEnabled() { return artwork.lookupEnabled(); }

	public List<PhotoChoice> choices(Studio.Job job, int index) throws IOException {
		return artwork.choices(job, index);
	}

	public static String credit(Studio.Photo photo) {
		if (photo.origin() == Studio.PhotoOrigin.AI) return "OpenAI  ·  AI 생성 이미지";
		return photo.origin() == null && !photo.titleCard()
				? limit(photo.credit() + "  ·  " + photo.license(), 44) : null;
	}

	static final class MusicFailure extends RuntimeException {
		MusicFailure(Throwable cause) { super(cause); }
	}

	private Path score(Studio.Job job) throws InterruptedException {
		try {
			if (job.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL) throw new IOException("Unsupported music mode");
			var style = MusicPresets.withPreset(job.script(), job.selection()).musicStyle();
			var track = music.compose(style, false);
			var output = Files.createTempFile("hype-score-", ".mp3");
			try {
				return Files.write(output, track);
			} catch (IOException failed) {
				Files.deleteIfExists(output);
				throw failed;
			}
		} catch (IOException | RuntimeException failed) {
			throw new MusicFailure(failed);
		}
	}

	public void render(Studio.Job job, long owner) {
		if (job.renderId() != null || job.publishedRenderId() != null) throw DomainException.conflict();
		boolean queued = job.status() == Studio.Status.VIDEO_PENDING;
		var token = queued ? job.id() : UUID.randomUUID();
		if (!queued) renditions.reserve(owner, token);
		try (var permit = slots.acquire()) {
			var shots = new ArrayList<LocalMovie.Shot>();
			for (var cut : job.script().cuts()) {
				var photo = cut.photo();
				if (photo == null) throw DomainException.conflict();
				shots.add(new LocalMovie.Shot(files.photo(job.id(), photo), false,
						cut.endSecond() - cut.startSecond(), credit(photo)));
			}
			Path generated = job.usesGeneratedMusic() ? score(job) : null;
			try {
				var soundtrack = job.audioUpload() == null ? generated : files.audio(job.id(), job.audioUpload());
				movie.compose(job.id(), shots, soundtrack, EditorResolution.FHD,
						(ready, target) -> projects.finish(job, owner, ready, target, token));
			} finally {
				if (generated != null) Files.deleteIfExists(generated);
			}
		} catch (IOException error) {
			throw new DomainException(DomainException.Reason.PROCESSING_FAILED, "Check images and audio", error);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		} finally {
			if (!queued) renditions.release(owner, token);
		}
	}
}
