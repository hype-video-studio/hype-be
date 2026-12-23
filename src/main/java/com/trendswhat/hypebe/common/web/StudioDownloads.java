package com.trendswhat.hypebe.common.web;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.UUID;

import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.http.ContentDisposition;

public final class StudioDownloads {
	private StudioDownloads() {}

	public static String original(UUID flow, Studio.Version source) {
		var suffix = source.id() == null ? "원본" : "원본 " + source.id().toString().substring(0, 8);
		return attachment(flow, source.script(), suffix, "mp4");
	}

	public static String edited(UUID flow, Studio.Script script, String export, boolean captions) {
		return attachment(flow, script, "편집본 " + export.substring(0, 8), captions ? "vtt" : "mp4");
	}

	private static String attachment(UUID flow, Studio.Script script, String suffix, String extension) {
		var title = script == null || script.title() == null ? "" : Normalizer.normalize(script.title(), Normalizer.Form.NFC);
		title = title.replaceAll("[\\p{C}\\p{Z}\\\\/:*?\"<>|]+", " ").replaceAll("^[. ]+|[. ]+$", "");
		if (title.isEmpty()) title = "Hype";
		// Leave room for the project and revision even with four-byte characters.
		title = title.substring(0, title.offsetByCodePoints(0, Math.min(40, title.codePointCount(0, title.length()))));
		var filename = title.stripTrailing() + " - " + suffix + " - " + flow + "." + extension;
		return ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString();
	}
}
