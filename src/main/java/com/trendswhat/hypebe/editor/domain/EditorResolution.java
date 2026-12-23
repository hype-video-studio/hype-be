package com.trendswhat.hypebe.editor.domain;

/** The timeline and placement coordinates stay in HD. Export typography uses the final pixel grid. */
public enum EditorResolution {
	HD(720, 1280), FHD(1080, 1920);

	public final int width;
	public final int height;

	EditorResolution(int width, int height) {
		this.width = width;
		this.height = height;
	}

	public int pixels(int hdPixels) {
		return Math.round(hdPixels * (width / 720f));
	}

	public int outputWidth(StudioTimeline.Canvas canvas) {
		return canvas == StudioTimeline.Canvas.LANDSCAPE ? height : width;
	}

	public int outputHeight(StudioTimeline.Canvas canvas) {
		return canvas == StudioTimeline.Canvas.PORTRAIT ? height : width;
	}

	// Use the long and short sides: FFmpeg may autorotate portrait phone footage.
	public static EditorResolution forInput(int width, int height) {
		return Math.min(width, height) >= FHD.width || Math.max(width, height) >= FHD.height ? FHD : HD;
	}

	public static EditorResolution orHD(EditorResolution requested) {
		return requested == null ? HD : requested;
	}
}
