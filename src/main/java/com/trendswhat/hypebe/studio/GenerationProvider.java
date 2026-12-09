package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Path;

interface GenerationProvider {
	record Result(String locator, Integer progress) {}

	interface ProgressReporting extends GenerationProvider {
		Result poll(String ticket);

		@Override
		default String result(String ticket) { return poll(ticket).locator(); }
	}

	String id();
	boolean available();
	default boolean canRead() { return available(); }
	String result(String ticket);
	void download(String locator, Path target) throws IOException;
}
