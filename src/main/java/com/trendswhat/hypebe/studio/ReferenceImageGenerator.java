package com.trendswhat.hypebe.studio;

interface ReferenceImageGenerator {
	String id();
	boolean available();
	byte[] generateScene(Studio.Cut cut);
	byte[] generate(Studio.Cut cut);
}
