package com.trendswhat.hypebe.project.dto;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioVisual;
import org.springframework.web.multipart.MultipartFile;

public final class LocalProjectDtos {
	private LocalProjectDtos() {}

	public record Created(UUID id) {}

	public record Input(MultipartFile file, String name, StudioVisual.Kind kind) {
		public static Input validate(MultipartFile file) {
			String original = file.getOriginalFilename();
			if (original == null || file.isEmpty()) throw DomainException.invalid();
			String name = original.replace('\\', '/').replaceAll("[\\p{Cntrl}]", "").strip();
			name = name.substring(name.lastIndexOf('/') + 1);
			if (name.length() > 140 || name.lastIndexOf('.') < 1) throw DomainException.invalid();
			var kind = StudioVisual.Kind.forUpload(name, file.getSize());
			return new Input(file, name, kind);
		}
	}
}
