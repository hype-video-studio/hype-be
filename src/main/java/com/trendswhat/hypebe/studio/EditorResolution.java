package com.trendswhat.hypebe.studio;

/** The timeline and placement coordinates stay in HD. Export typography uses the final pixel grid. */
enum EditorResolution {
	HD(720, 1280), FHD(1080, 1920);

	final int width;
	final int height;

	EditorResolution(int width, int height) {
		this.width = width;
		this.height = height;
	}

	int pixels(int hdPixels) {
		return Math.round(hdPixels * (width / 720f));
	}

	int outputWidth(StudioTimeline.Canvas canvas) {
		return canvas == StudioTimeline.Canvas.LANDSCAPE ? height : width;
	}

	int outputHeight(StudioTimeline.Canvas canvas) {
		return canvas == StudioTimeline.Canvas.PORTRAIT ? height : width;
	}

	// Use the long and short sides: FFmpeg may autorotate portrait phone footage.
	static EditorResolution forInput(int width, int height) {
		return Math.min(width, height) >= FHD.width || Math.max(width, height) >= FHD.height ? FHD : HD;
	}

	static EditorResolution orHD(EditorResolution requested) {
		return requested == null ? HD : requested;
	}
}
