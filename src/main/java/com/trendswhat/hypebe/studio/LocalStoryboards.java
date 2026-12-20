package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.flow.service.FlowIdeas;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Resolve storyboard photos and render the approved local video. */
@Service
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalStoryboards {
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

	boolean instrumentalAvailable() { return music.installed(); }

	static List<String> approvedRoute(FlowIdeas.Idea idea, List<String> request) {
		var allowed = idea.treatment() == null ? idea.itinerary() : idea.treatment().choices();
		var route = request.isEmpty() ? idea.itinerary() : request;
		if (!allowed.containsAll(route) || route.size() != idea.itinerary().size() || route.stream().distinct().count() != route.size())
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		return route;
	}

	private static String limit(String value, int max) {
		if (value.length() <= max) return value;
		return value.substring(0, Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max);
	}

	Studio.Script resolve(UUID id, Studio.Script script) {
		try {
			return artwork.complete(id, script);
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Cannot prepare project images", error);
		}
	}

	boolean lookupEnabled() { return artwork.lookupEnabled(); }

	List<StudioReferences.Choice> choices(Studio.Job job, int index) throws IOException {
		return artwork.choices(job, index);
	}

	static String credit(Studio.Photo photo) {
		if (photo.origin() == Studio.PhotoOrigin.AI) return "OpenAI  ·  AI 생성 이미지";
		return photo.origin() == null && !photo.url().startsWith("urn:hype:card:")
				? limit(photo.credit() + "  ·  " + photo.license(), 44) : null;
	}

	static final class MusicFailure extends RuntimeException {
		MusicFailure(Throwable cause) { super(cause); }
	}

	private Path score(Studio.Job job) throws InterruptedException {
		try {
			if (job.selection().audioMode() != Studio.AudioMode.INSTRUMENTAL) throw new IOException("Unsupported music mode");
			var style = LocalMusic.withPreset(job.script(), job.selection()).musicStyle();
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

	void render(Studio.Job job, long owner) {
		if (job.renderId() != null || job.publishedRenderId() != null) throw new ResponseStatusException(HttpStatus.CONFLICT);
		if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
		try {
			var shots = new ArrayList<LocalMovie.Shot>();
			for (var cut : job.script().cuts()) {
				var photo = cut.photo();
				if (photo == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
				shots.add(new LocalMovie.Shot(files.photo(job.id(), shots.size(), photo), false,
						cut.endSecond() - cut.startSecond(), credit(photo)));
			}
			Path generated = job.usesGeneratedMusic() ? score(job) : null;
			try {
				var soundtrack = job.audioUpload() == null ? generated : files.audio(job.id(), job.audioUpload());
				movie.compose(job.id(), shots, soundtrack, EditorResolution.FHD,
						(ready, target) -> projects.finish(job, owner, ready, target));
			} finally {
				if (generated != null) Files.deleteIfExists(generated);
			}
		} catch (IOException error) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Check images and audio", error);
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		} finally {
			slots.release();
		}
	}
}
