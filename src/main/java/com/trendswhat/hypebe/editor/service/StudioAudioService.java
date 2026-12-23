package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.dto.EditorDtos.AudioView;
import com.trendswhat.hypebe.editor.repository.StudioAudioRepository;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Service;

@Service
public class StudioAudioService {
	private final StudioQueries queries;
	private final StudioAudioRepository audio;
	private final StudioFiles files;
	private final StudioTranscodeSlots ffmpeg;

	public StudioAudioService(StudioQueries queries, StudioAudioRepository audio, StudioFiles files,
			StudioTranscodeSlots ffmpeg) {
		this.queries = queries;
		this.audio = audio;
		this.files = files;
		this.ffmpeg = ffmpeg;
	}

	public AudioView view(UUID id, long owner) {
		queries.load(id, owner);
		return new AudioView(audio.arrangement(id), audio.media(id));
	}

	public StudioAudio.Media upload(UUID id, String name, long owner, long length, InputStreamSource source) {
		queries.load(id, owner);
		if (length > StudioAudio.MAX_UPLOAD_BYTES) throw new DomainException(DomainException.Reason.MEDIA_TOO_LARGE);
		String label = name.replaceAll("[\\p{Cntrl}]", "").strip();
		if (label.isEmpty() || label.length() > 160) throw DomainException.invalid();
		if (audio.media(id).size() >= StudioAudio.MAX_ASSETS) throw DomainException.conflict();
		try (var permit = ffmpeg.acquire(); var input = source.getInputStream()) {
			var media = EditorAudioTracks.save(files, id, label, input);
			boolean stored = false;
			try {
				stored = audio.add(id, owner, media);
				if (!stored) throw DomainException.conflict();
				return media;
			} finally {
				if (!stored) Files.deleteIfExists(files.editorAudio(id, media.id()));
			}
		} catch (IOException ex) {
			throw DomainException.processingFailed();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	public Path media(UUID id, UUID media, long owner) {
		queries.load(id, owner);
		requireMedia(id, media);
		return files.editorAudio(id, media);
	}

	public List<Integer> waveform(UUID id, UUID media, long owner) {
		queries.load(id, owner);
		var asset = requireMedia(id, media);
		try {
			return EditorAudioTracks.waveform(files, id, asset);
		} catch (IOException error) {
			throw DomainException.missing();
		}
	}

	public StudioAudio.Arrangement save(UUID id, long owner, StudioAudio.Arrangement edit) {
		queries.load(id, owner);
		List<StudioAudio.Clip> clips;
		try {
			clips = StudioAudio.sortedPlacements(edit.clips(), audio.media(id));
		} catch (IllegalArgumentException invalid) {
			throw DomainException.processingFailed();
		}
		return audio.save(id, owner, new StudioAudio.Arrangement(edit.revision(), edit.keepOriginal(), clips))
				.orElseThrow(DomainException::conflict);
	}

	private StudioAudio.Media requireMedia(UUID id, UUID media) {
		return audio.media(id).stream().filter(item -> item.id().equals(media)).findFirst()
				.orElseThrow(DomainException::missing);
	}
}
