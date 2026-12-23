package com.trendswhat.hypebe.generation.domain;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** A horizontal motion strip within an otherwise unchanged FHD portrait. */
public final class MotionArea {
	static final int WIDTH = 1080, HEIGHT = 612, LAST = 1920 - HEIGHT;
	public static final int PAD_X = 4, PAD_Y = 46;
	private static final int FEATHER = 82;

	private MotionArea() {}

	public static boolean valid(int top) {
		return top >= 0 && top <= LAST && top % 2 == 0;
	}

	private static BufferedImage read(byte[] portrait, int top) throws IOException {
		if (!valid(top) || portrait == null) throw new IOException("Invalid motion area");
		var image = ImageIO.read(new ByteArrayInputStream(portrait));
		if (image == null || image.getWidth() != WIDTH || image.getHeight() != 1920)
			throw new IOException("Expected FHD portrait");
		return image;
	}

	public static byte[] extract(byte[] portrait, int top) throws IOException {
		return png(read(portrait, top).getSubimage(0, top, WIDTH, HEIGHT));
	}

	// The network works on a 1088 by 704 grid. Keep real neighboring rows
	// where available and extend only the sides that leave the photograph.
	public static byte[] fullWidth(byte[] portrait, int top) throws IOException {
		var photo = read(portrait, top);
		var area = new BufferedImage(WIDTH + 2 * PAD_X, HEIGHT + 2 * PAD_Y, BufferedImage.TYPE_INT_RGB);
		var row = new int[area.getWidth()];
		for (int y = 0; y < area.getHeight(); y++) {
			int source = Math.clamp(top + y - PAD_Y, 0, photo.getHeight() - 1);
			photo.getRGB(0, source, WIDTH, 1, row, PAD_X, row.length);
			Arrays.fill(row, 0, PAD_X, row[PAD_X]);
			Arrays.fill(row, PAD_X + WIDTH, row.length, row[PAD_X + WIDTH - 1]);
			area.setRGB(0, y, row.length, 1, row, 0, row.length);
		}
		return png(area);
	}

	private static byte[] png(BufferedImage area) throws IOException {
		try (var data = new ByteArrayOutputStream()) {
			if (!ImageIO.write(area, "png", data)) throw new IOException("No PNG encoder");
			return data.toByteArray();
		}
	}

	// If the optional GPU pass is unavailable, preserve framing over the interpolated shot.
	public static void cover(byte[] portrait, int top, Path output) throws IOException {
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
