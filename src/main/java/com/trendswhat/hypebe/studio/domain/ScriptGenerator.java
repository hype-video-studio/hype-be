package com.trendswhat.hypebe.studio.domain;

import java.util.List;
import java.util.function.Supplier;

public interface ScriptGenerator {
	record PhotoInput(String place, Studio.Photo photo, byte[] jpeg) {}

	String id();
	boolean available();

	Studio.Draft generate(String topic, Studio.Selection selection);

	default Studio.Draft generate(String topic, Studio.Selection selection, Supplier<List<PhotoInput>> referencePhotos) {
		return generate(topic, selection);
	}
}
