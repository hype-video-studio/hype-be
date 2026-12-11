package com.trendswhat.hypebe.studio;

import java.util.List;
import java.util.function.Supplier;

interface ScriptGenerator {
	record PhotoInput(String place, Studio.Photo photo, byte[] jpeg) {}

	String id();
	boolean available();

	Studio.Draft generate(String topic, Studio.Selection selection);

	default Studio.Draft generate(String topic, Studio.Selection selection, Supplier<List<PhotoInput>> referencePhotos) {
		return generate(topic, selection);
	}
}
