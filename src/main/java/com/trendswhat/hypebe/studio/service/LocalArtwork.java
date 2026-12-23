package com.trendswhat.hypebe.studio.service;

import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.trendswhat.hypebe.flow.service.LocalPlaces;
import com.trendswhat.hypebe.studio.domain.PhotoChoice;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "studio.script.provider", havingValue = "local")
class LocalArtwork {
	private final LocalPlaces places;
	private final StudioFiles files;
	private Font font;
	@Value("${studio.local-photos.enabled:false}")
	private boolean lookup;

	LocalArtwork(LocalPlaces places, StudioFiles files) {
		this.places = places;
		this.files = files;
	}

	private synchronized Font typeface() throws IOException {
		if (font != null) return font;
		var directory = Files.createTempDirectory("hype-type-");
		try {
			font = MediaProcess.prepareTitleFont(directory);
			return font;
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Font preparation interrupted", ex);
		} finally {
			MediaProcess.clear(directory);
		}
	}

	private byte[] titleCard(String place, int index) throws IOException {
		var image = new BufferedImage(720, 1280, BufferedImage.TYPE_INT_RGB);
		var g = image.createGraphics();
		try {
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			var colors = new int[] {0x16486B, 0x145357, 0x473669, 0x803349};
			g.setPaint(new GradientPaint(0, 0, new Color(colors[index % colors.length]), 210, 1280, new Color(0x101726)));
			g.fillRect(0, 0, 720, 1280);
			g.setColor(new Color(0xD7E5F4));
			g.setFont(typeface().deriveFont(27f));
			g.drawString("HYPE    /    STORYBOARD", 56, 106);
			g.drawLine(56, 143, 664, 143);
			g.setFont(typeface().deriveFont(29f));
			g.drawString("SCENE    0" + (index + 1), 56, 445);
			g.setColor(Color.WHITE);
			var compact = place.replaceAll("\\s+", " ").strip();
			float size = compact.length() <= 16 ? 70f : compact.length() < 34 ? 50f : 33f;
			g.setFont(typeface().deriveFont(Font.BOLD, size));
			var metrics = g.getFontMetrics();
			String line = "";
			int baseline = 560;
			for (int code : compact.codePoints().toArray()) {
				String next = new String(Character.toChars(code));
				if (metrics.stringWidth(line + next) > 604) {
					g.drawString(line, 56, baseline);
					baseline += (int)(size * 1.35);
					line = "";
				}
				line += next;
			}
			g.drawString(line, 56, baseline);
			g.setColor(new Color(255, 255, 255, 48));
			for (int i = 0; i < 13; i++) g.drawOval(175 + i * 15, 934 + i * 17, 900, 900);
		} finally {
			g.dispose();
		}
		var output = new ByteArrayOutputStream();
		if (!ImageIO.write(image, "jpg", output)) throw new IOException("JPEG encoder unavailable");
		return output.toByteArray();
	}

	private Studio.Photo write(UUID id, Studio.Photo photo, byte[] bytes) throws IOException {
		var path = files.photo(id, photo);
		Files.createDirectories(path.getParent());
		var hash = Studio.digest(bytes);
		if (!hash.equals(files.photoFingerprint(id, photo))) {
			var staged = Files.createTempFile(path.getParent(), ".local-", ".jpg");
			try {
				Files.write(staged, bytes);
				Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} finally {
				Files.deleteIfExists(staged);
			}
		}
		return photo.withHash(hash);
	}

	private Studio.Photo image(UUID id, LocalPlaces.Place place) throws IOException {
		var photo = new Studio.Photo(place.source(), place.source(), "한국관광공사", "공공누리 제1유형",
				"https://www.kogl.or.kr/info/licenseType1.do", place.id(), null);
		return write(id, photo, place.resource().getContentAsByteArray());
	}

	private Studio.Photo card(UUID id, String label, int index) throws IOException {
		var bytes = titleCard(label, index);
		return write(id, new Studio.Photo("urn:hype:card:" + Studio.digest(bytes), null, "Hype", "장면 카드"), bytes);
	}

	Studio.Script complete(UUID id, Studio.Script script) throws IOException {
		var cuts = new ArrayList<Studio.Cut>();
		var used = new HashSet<String>();
		for (var cut : script.cuts()) {
			var photo = cut.photo();
			var previous = cuts.isEmpty() ? null : cuts.getLast();
			if (photo == null || !Files.isRegularFile(files.photo(id, photo))) {
				var place = places.find(cut.place());
				if (previous != null && cut.continuesMotionFrom(previous)) photo = previous.photo();
				else if (place.isPresent() && !used.contains(place.get().source())) {
					var candidate = image(id, place.get());
					photo = ShotLight.forCut(cut).matches(candidate, files.photo(id, candidate)) ? candidate : null;
				} else photo = lookup ? null : card(id, cut.place(), cuts.size());
			}
			cuts.add(cut.withPhoto(photo));
			if (photo != null) used.add(photo.url());
		}
		return script.withCuts(List.copyOf(cuts));
	}

	boolean lookupEnabled() { return lookup; }

	List<PhotoChoice> choices(Studio.Job job, int index) throws IOException {
		var cut = job.script().cuts().get(index);
		var photos = new ArrayList<Studio.Photo>();
		if (cut.photo() != null && !cut.photo().titleCard() && Files.isRegularFile(files.photo(job.id(), cut.photo()))) {
			photos.add(cut.photo().withHash(files.photoFingerprint(job.id(), cut.photo())));
		}
		var place = places.find(cut.place());
		if (place.isPresent() && job.script().cuts().stream().noneMatch(c -> c.photo() != null
				&& c.photo().url().equals(place.get().source()))) {
			var candidate = image(job.id(), place.get());
			if (ShotLight.forCut(cut).matches(candidate, files.photo(job.id(), candidate))) photos.add(candidate);
		}
		return photos.stream().map(p -> new PhotoChoice(StudioFiles.photoKey(p), p)).toList();
	}
}
