package com.trendswhat.hypebe.studio.service;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import static com.trendswhat.hypebe.studio.domain.Studio.MAX_PHOTO_BYTES;

public final class ReferenceImages {
	private ReferenceImages() {}

	// Project references may later be cropped for an FHD camera pass. Limit their
	// dimensions and strip embedded metadata without the thumbnail JPEG preset.
	static byte[] referenceJpeg(BufferedImage image) throws IOException {
		var writers = ImageIO.getImageWritersByFormatName("jpeg");
		if (!writers.hasNext()) throw new IOException("JPEG encoder unavailable");
		var writer = writers.next();
		var buffer = new ByteArrayOutputStream();
		try (var output = new MemoryCacheImageOutputStream(buffer)) {
			var options = writer.getDefaultWriteParam();
			options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			options.setCompressionQuality(0.95f);
			writer.setOutput(output);
			writer.write(null, new IIOImage(image, null, null), options);
		} finally {
			writer.dispose();
		}
		if (buffer.size() > MAX_PHOTO_BYTES) throw new IOException("Reference too large");
		return buffer.toByteArray();
	}

	static BufferedImage fitReference(BufferedImage source, int longestSide) {
		double scale = Math.min(1.0, (double) longestSide / Math.max(source.getWidth(), source.getHeight()));
		var rgb = new BufferedImage(Math.max(1, (int) (source.getWidth() * scale)),
				Math.max(1, (int) (source.getHeight() * scale)), BufferedImage.TYPE_INT_RGB);
		var graphics = rgb.createGraphics();
		try {
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			graphics.drawImage(source, 0, 0, rgb.getWidth(), rgb.getHeight(), Color.BLACK, null);
		} finally {
			graphics.dispose();
		}
		return rgb;
	}

	public static BufferedImage portrait(Path cached) throws IOException {
		return portrait(cached, 720, 1280);
	}

	// The optional camera pass uses a lossless reference, separate from the small model input.
	public static byte[] portraitReference(Path cached) {
		try (var image = new ByteArrayOutputStream()) {
			if (ImageIO.write(portrait(cached, 1080, 1920), "png", image) && image.size() <= 8_000_000)
				return image.toByteArray();
		} catch (IOException ignored) { /* Retain the generated video if the reference is no longer readable. */ }
		return null;
	}

	private static BufferedImage portrait(Path cached, int width, int height) throws IOException {
		var source = readLocalPhoto(cached, 1);
		int cropWidth = (int) Math.max(1, Math.min(source.getWidth(), (long) source.getHeight() * width / height));
		int cropHeight = (int) Math.max(1, Math.min(source.getHeight(), (long) source.getWidth() * height / width));
		int x = (source.getWidth() - cropWidth) / 2;
		int y = (source.getHeight() - cropHeight) / 2;
		var portrait = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		var graphics = portrait.createGraphics();
		try {
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			graphics.drawImage(source, 0, 0, width, height, x, y, x + cropWidth, y + cropHeight, null);
		} finally {
			graphics.dispose();
		}
		return portrait;
	}

	// A 720 × 1280 RGB PNG fits in the worker's 4 MB JSON line even after Base64.
	public static byte[] motionInput(Path cached) throws IOException {
		try (var image = new ByteArrayOutputStream()) {
			if (!ImageIO.write(portrait(cached), "png", image) || image.size() > 2_900_000)
				throw new IOException("Could not prepare motion reference");
			return image.toByteArray();
		}
	}

	public static byte[] portraitJpeg(Path cached) throws IOException {
		try (var image = new ByteArrayOutputStream()) {
			if (!ImageIO.write(portrait(cached), "jpeg", image)) throw new IOException("JPEG encoder unavailable");
			return image.toByteArray();
		}
	}

	static BufferedImage readLocalPhoto(Path source) throws IOException {
		return readLocalPhoto(source, 240);
	}

	public static BufferedImage readLocalPhoto(Path source, int minimumSide) throws IOException {
		try (var input = ImageIO.createImageInputStream(source.toFile())) {
			if (input == null) throw new IOException("Unsupported image");
			var readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) throw new IOException("Unsupported image");
			var reader = readers.next();
			try {
				if (!List.of("JPEG", "PNG").contains(reader.getFormatName().toUpperCase(Locale.ROOT))) {
					throw new IOException("Only JPEG and PNG images are supported");
				}
				reader.setInput(input, true, true);
				int width = reader.getWidth(0);
				int height = reader.getHeight(0);
				if (width < minimumSide || height < minimumSide || (long) width * height > 24_000_000) {
					throw new IOException("Unsupported image dimensions");
				}
				return reader.read(0);
			} finally {
				reader.dispose();
			}
		}
	}
}
