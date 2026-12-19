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

	static EditorResolution orHD(EditorResolution requested) {
		return requested == null ? HD : requested;
	}
}
