package com.trendswhat.hypebe.studio;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;

import javax.imageio.ImageIO;

/** A horizontal motion strip within an otherwise unchanged FHD portrait. */
final class MotionArea {
	static final int WIDTH = 1080, HEIGHT = 612, LAST = 1920 - HEIGHT;
	private static final int FEATHER = 82;

	private MotionArea() {}

	static boolean valid(int top) {
		return top >= 0 && top <= LAST && top % 2 == 0;
	}

	private static BufferedImage read(byte[] portrait, int top) throws IOException {
		if (!valid(top) || portrait == null) throw new IOException("Invalid motion area");
		var image = ImageIO.read(new ByteArrayInputStream(portrait));
		if (image == null || image.getWidth() != WIDTH || image.getHeight() != 1920)
			throw new IOException("Expected FHD portrait");
		return image;
	}

	static byte[] extract(byte[] portrait, int top) throws IOException {
		var area = read(portrait, top).getSubimage(0, top, WIDTH, HEIGHT);
		try (var data = new ByteArrayOutputStream()) {
			if (!ImageIO.write(area, "png", data)) throw new IOException("No PNG encoder");
			return data.toByteArray();
		}
	}

	// If the optional GPU pass is unavailable, preserve framing over the interpolated shot.
	static void cover(byte[] portrait, int top, Path output) throws IOException {
		var image = read(portrait, top);
		var cover = new BufferedImage(WIDTH, 1920, BufferedImage.TYPE_INT_ARGB);
		var row = new int[WIDTH];
		for (int y = 0; y < 1920; y++) {
			int edge = Math.min(top == 0 ? FEATHER : y - top, top == LAST ? FEATHER : top + HEIGHT - 1 - y);
			double x = Math.clamp(edge / (double) FEATHER, 0., 1.);
			int alpha = 255 - (int) Math.round(255 * x * x * (3. - 2. * x));
			image.getRGB(0, y, WIDTH, 1, row, 0, WIDTH);
			for (int i = 0; i < WIDTH; i++) row[i] = (row[i] & 0xffffff) | (alpha << 24);
			cover.setRGB(0, y, WIDTH, 1, row, 0, WIDTH);
		}
		if (!ImageIO.write(cover, "png", output.toFile())) throw new IOException("No PNG encoder");
	}
}
