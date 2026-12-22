package com.trendswhat.hypebe.editor.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.core.io.ClassPathResource;

public final class StudioExportBundle {
	private StudioExportBundle() {}

	static String credits(Studio.Script script) throws IOException {
		var lines = new LinkedHashSet<String>();
		for (var cut : script.cuts()) {
			var photo = cut.photo();
			if (photo == null || photo.origin() != null || photo.sourceUrl() == null) continue;
			if (photo.sourceUrl().equals("/edit/gyeongju-credits.txt")) {
				return new ClassPathResource("studio/credits.txt").getContentAsString(StandardCharsets.UTF_8);
			}
			if (!photo.sourceUrl().startsWith("https://") && !photo.sourceUrl().startsWith("http://")) continue;
			lines.add(cut.place() + "\n" + photo.credit() + " · " + photo.license() + "\n" + photo.sourceUrl()
					+ "\n" + Objects.toString(photo.licenseUrl(), ""));
		}
		return lines.isEmpty() ? "" : "\uFEFF사진 출처\n\n" + String.join("\n\n", lines) + "\n";
	}

	public static void write(OutputStream target, String revision, Path movie, Path captions, String credits) throws IOException {
		var tag = revision.substring(0, 8);
		var name = "Hype-" + tag;
		// Stream the MP4 directly. Compressing H.264 a second time wastes time and disk space.
		try (var zip = new ZipOutputStream(target, StandardCharsets.UTF_8)) {
			zip.setLevel(Deflater.NO_COMPRESSION);
			zip.putNextEntry(new ZipEntry(name + ".mp4"));
			Files.copy(movie, zip);
			zip.closeEntry();
			zip.setLevel(Deflater.BEST_SPEED);
			if (captions != null) {
				zip.putNextEntry(new ZipEntry(name + ".vtt"));
				Files.copy(captions, zip);
				zip.closeEntry();
			}
			if (!credits.isBlank()) text(zip, "출처.txt", credits);
			text(zip, "편집본.txt", "\uFEFFHype 내보내기 " + tag + "\n\n"
					+ "이 PC의 원래 프로젝트에서 영상 다운로드를 누르고 내보낸 기록을 여세요.\n"
					+ tag + " 버전의 사본을 열어 편집을 계속할 수 있어요.\n"
					+ "원본 미디어와 편집 기록은 이 PC에 보관돼요. 이 ZIP에는 배포용 파일만 들어 있어요.\n");
		}
	}

	private static void text(ZipOutputStream zip, String name, String body) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		zip.write(body.getBytes(StandardCharsets.UTF_8));
		zip.closeEntry();
	}
}
