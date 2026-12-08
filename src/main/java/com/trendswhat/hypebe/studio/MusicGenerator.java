package com.trendswhat.hypebe.studio;

import java.io.IOException;
import java.nio.file.Path;

interface MusicGenerator {
	String id();
	boolean available();
	String submit(Studio.Script script, Studio.AudioMode mode);
	String result(String ticket);
	void download(String locator, Path target) throws IOException;
}
