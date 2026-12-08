package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Path;

import java.util.List;
import java.util.UUID;

interface MediaGenerator {
	String id();
	boolean available();
	int minimumSeconds();
	int maximumSeconds();
	int maximumReferences();
	default boolean reusesImageReferences() { return false; }
	String submitSegment(UUID flow, Studio.Segment segment, List<Studio.Cut> cuts);
	String result(String ticket);
	void download(String locator, Path target) throws IOException;

	class QueueFull extends RuntimeException {}

	class Rejected extends RuntimeException {
		Rejected() { super("The media provider rejected the request"); }
	}
}
