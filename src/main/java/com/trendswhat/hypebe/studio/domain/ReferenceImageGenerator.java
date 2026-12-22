package com.trendswhat.hypebe.studio.domain;

public interface ReferenceImageGenerator {
	String id();
	boolean available();
	byte[] generateScene(Studio.Cut cut);
	byte[] generate(Studio.Cut cut);
}
