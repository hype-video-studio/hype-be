package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Path;

interface GenerationProvider {
	String id();
	boolean available();
	default boolean canRead() { return available(); }
	String result(String ticket);
	void download(String locator, Path target) throws IOException;
}
