package com.trendswhat.hypebe.generation.domain;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DepthCameraTest {
	static final int FRAME = 288 * 512 * 3;

	private BufferedImage gradient() {
		var texture = new BufferedImage(720, 1280, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < 1280; y++) for (int x = 0; x < 720; x++)
			texture.setRGB(x, y, ((x / 3) << 16) | ((y / 6) << 8) | 73);
		return texture;
	}

	@Test void differentDepthPlanesTravelAtDifferentRatesAndKeepCorrectColors() throws Exception {
		var depth = new byte[DepthCamera.W * DepthCamera.H];
		Arrays.fill(depth, depth.length / 2, depth.length, (byte) 255);
		var camera = new DepthCamera(gradient(), depth, DepthCamera.Path.RIGHT, 2, 0);
		var out = new ByteArrayOutputStream();
		camera.stream(out, 3, true);
		byte[] frames = out.toByteArray();
		assertEquals(3 * FRAME, frames.length);
		int background = 3 * (128 * 288 + 144);
		int foreground = 3 * (384 * 288 + 144);
		int far = frames[2 * FRAME + background] - frames[background];
		int near = frames[2 * FRAME + foreground] - frames[foreground];
		assertTrue(near > 6 && far < 0);
		assertEquals(73, frames[foreground + 2]);
		assertEquals(73, frames[3 * FRAME - 1]);
	}

	@Test void allMovementsStayWithinTextureAtFullStrength() throws Exception {
		var source = gradient();
		var map = new byte[DepthCamera.W * DepthCamera.H];
		Arrays.fill(map, (byte) 255);
		for (var path : DepthCamera.Path.values()) {
			var camera = new DepthCamera(source, map, path, 3, 0);
			camera.stream(java.io.OutputStream.nullOutputStream(), 3, true);
		}
		assertThrows(IllegalArgumentException.class,
				() -> new DepthCamera(source, new byte[1], DepthCamera.Path.RIGHT, 1, 0));
	}
}
