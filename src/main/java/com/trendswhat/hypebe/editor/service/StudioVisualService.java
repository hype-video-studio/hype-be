package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import com.trendswhat.hypebe.editor.repository.StudioVisualRepository;
import com.trendswhat.hypebe.studio.service.StudioFiles;
import com.trendswhat.hypebe.studio.service.StudioQueries;
import com.trendswhat.hypebe.studio.service.StudioTranscodeSlots;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Service;

@Service
public class StudioVisualService {
	private final StudioQueries queries;
	private final StudioVisualRepository visuals;
	private final StudioFiles files;
	private final StudioTranscodeSlots slots;

	public StudioVisualService(StudioQueries queries, StudioVisualRepository visuals, StudioFiles files,
			StudioTranscodeSlots slots) {
		this.queries = queries;
		this.visuals = visuals;
		this.files = files;
		this.slots = slots;
	}

	public List<StudioVisual.Asset> assets(UUID id, long owner) {
		queries.load(id, owner);
		return visuals.assets(id);
	}

	public StudioVisual.Asset upload(UUID id, String name, long owner, long length, InputStreamSource source) {
		queries.load(id, owner);
		var label = name.replaceAll("[\\p{Cntrl}]", "").strip();
		if (label.isBlank() || label.length() > 140) throw DomainException.invalid();
		var kind = StudioVisual.Kind.forUpload(label, length);
		if (visuals.assets(id).size() >= StudioVisual.MAX_ASSETS) throw DomainException.conflict();
		try (var permit = slots.acquire(); var input = source.getInputStream()) {
			var asset = EditorVisuals.save(files, id, label, kind, input);
			boolean stored = false;
			try {
				stored = visuals.add(id, owner, asset);
				if (!stored) throw DomainException.conflict();
				return asset;
			} finally {
				if (!stored) {
					Files.deleteIfExists(files.editorVisualThumbnail(id, asset));
					Files.deleteIfExists(files.editorVisual(id, asset));
				}
			}
		} catch (IOException error) {
			throw DomainException.processingFailed();
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw DomainException.unavailable();
		}
	}

	public record Media(Path path, boolean photo) {}

	public Media media(UUID id, UUID media, long owner, boolean thumbnail) {
		queries.load(id, owner);
		var asset = visuals.assets(id).stream().filter(item -> item.id().equals(media)).findFirst()
				.orElseThrow(DomainException::missing);
		var path = thumbnail ? files.editorVisualThumbnail(id, asset) : files.editorVisual(id, asset);
		return new Media(path, asset.kind() == StudioVisual.Kind.PHOTO);
	}
}
