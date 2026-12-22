package com.trendswhat.hypebe.generation.domain;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Pinhole camera moving through a surface reconstructed from relative inverse depth.
 * The texture is a 720 × 1280 crop. Use a soft depth boundary where the source
 * cannot reveal what was behind a foreground object.
 */
public final class DepthCamera {
	public enum Path { AUTO, PUSH, PULL, LEFT, RIGHT, RISE }
	public static final int W = 144, H = 256;
	private static final int WIDTH = 720, HEIGHT = 1280;
	private final int[] texture;
	private final float[] depth;
	private final Path direction;
	private final float strength;

	public DepthCamera(BufferedImage image, byte[] map, Path path, int amount, int shot) {
		if (map.length != W * H || amount < 1 || amount > 3 || image.getWidth() != WIDTH
				|| image.getHeight() != HEIGHT || image.getType() != BufferedImage.TYPE_INT_RGB)
			throw new IllegalArgumentException();
		texture = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
		depth = surface(map);
		direction = path != Path.AUTO ? path : switch (shot % 5) {
			case 1 -> Path.RIGHT;
			case 2 -> Path.RISE;
			case 3 -> Path.PULL;
			case 4 -> Path.LEFT;
			default -> Path.PUSH;
		};
		strength = switch (amount) {
			case 1 -> .5f;
			case 3 -> 1.25f;
			default -> .85f;
		};
	}

	private static float[] surface(byte[] map) {
		var z = new float[W * H];
		for (int i = 0; i < z.length; i++) z[i] = .34f + .66f * (map[i] & 255) / 255f;
		// Bound the derivative so rays on either side of a silhouette stay ordered.
		var tmp = new float[z.length];
		for (int pass = 0; pass < 3; pass++) {
			for (int y = 0; y < H; y++) {
				for (int x = 0; x < W; x++) {
					float sum = 0;
					for (int d = -3; d <= 3; d++) sum += z[y * W + Math.clamp(x + d, 0, W - 1)];
					tmp[y * W + x] = sum / 7f;
				}
			}
			for (int y = 0; y < H; y++) {
				for (int x = 0; x < W; x++) {
					float sum = 0;
					for (int d = -3; d <= 3; d++) sum += tmp[Math.clamp(y + d, 0, H - 1) * W + x];
					z[y * W + x] = sum / 7f;
				}
			}
		}
		return z;
	}

	private float sample(float u, float v) {
		float x = Math.clamp(u * W - .5f, 0f, W - 1.001f);
		float y = Math.clamp(v * H - .5f, 0f, H - 1.001f);
		int i = (int) y * W + (int) x;
		x -= (int) x;
		y -= (int) y;
		float top = depth[i] + (depth[i + 1] - depth[i]) * x;
		float bottom = depth[i + W] + (depth[i + W + 1] - depth[i + W]) * x;
		return top + (bottom - top) * y;
	}

	// Invert the camera projection along each ray. Grid spacing is at most 5 px.
	private void project(float time, float[] u, float[] v) {
		float eased = time * (.58f + .42f * time * (3 - 2 * time));
		float travel = (2 * eased - 1) * strength;
		float tx = 0, ty = 0, tz = 0;
		switch (direction) {
			case PUSH -> tz = .102f * strength * eased;
			case PULL -> tz = .102f * strength * (1 - eased);
			case LEFT -> tx = -.048f * travel;
			case RIGHT -> tx = .048f * travel;
			case RISE -> ty = -.036f * travel;
			default -> throw new IllegalStateException();
		}
		float zoom = 1.014f + strength * (tx != 0 ? .069f : ty != 0 ? .055f : 0f);
		for (int y = 0, k = 0; y <= H; y++) {
			float vy = ((float) y / H - .5f) / zoom - .48f * ty;
			for (int x = 0; x <= W; x++, k++) {
				float vx = ((float) x / W - .5f) / zoom - .48f * tx;
				float dx = tx - vx * tz, dy = ty - vy * tz;
				float d = sample(.5f + vx, .5f + vy);
				for (int i = 0; i < 3; i++) d = .35f * d + .65f * sample(.5f + vx + dx * d, .5f + vy + dy * d);
				u[k] = Math.clamp((.5f + vx + dx * d) * WIDTH - .5f, 0f, WIDTH - 1.01f);
				v[k] = Math.clamp((.5f + vy + dy * d) * HEIGHT - .5f, 0f, HEIGHT - 1.01f);
			}
		}
	}

	private static int mix(int a, int b, int t) {
		int rb = ((a & 0xff00ff) * (256 - t) + (b & 0xff00ff) * t + 0x800080) >>> 8;
		int g = ((a & 0xff00) * (256 - t) + (b & 0xff00) * t + 0x8000) >>> 8;
		return (rb & 0xff00ff) | (g & 0xff00);
	}

	private int color(float x, float y) {
		int offset = (int) y * WIDTH + (int) x;
		int wx = (int) ((x - (int) x) * 256), wy = (int) ((y - (int) y) * 256);
		int a = mix(texture[offset], texture[offset + 1], wx);
		int b = mix(texture[offset + WIDTH], texture[offset + WIDTH + 1], wx);
		return mix(a, b, wy);
	}

	public void stream(OutputStream out, int frames, boolean preview) throws IOException {
		int step = preview ? 2 : 5;
		int width = W * step, height = H * step;
		var pixels = new byte[width * height * 3];
		var u = new float[(W + 1) * (H + 1)];
		var v = new float[u.length];
		for (int frame = 0; frame < frames; frame++) {
			project((float) frame / (frames - 1), u, v);
			int p = 0;
			for (int y = 0; y < height; y++) {
				int start = y / step * (W + 1);
				float f = ((y % step) + .5f) / step;
				float x0 = u[start] + (u[start + W + 1] - u[start]) * f;
				float y0 = v[start] + (v[start + W + 1] - v[start]) * f;
				for (int k = start + 1; k <= start + W; k++) {
					float x1 = u[k] + (u[k + W + 1] - u[k]) * f;
					float y1 = v[k] + (v[k + W + 1] - v[k]) * f;
					float dx = (x1 - x0) / step, dy = (y1 - y0) / step;
					for (int i = 0; i < step; i++) {
						int rgb = color(x0 + dx * (i + .5f), y0 + dy * (i + .5f));
						pixels[p++] = (byte) (rgb >> 16);
						pixels[p++] = (byte) (rgb >> 8);
						pixels[p++] = (byte) rgb;
					}
					x0 = x1;
					y0 = y1;
				}
			}
			out.write(pixels);
		}
	}
}
