package com.trendswhat.hypebe.studio;

interface ReferenceImageGenerator {
	String id();
	boolean available();
	byte[] generate(Studio.Cut cut);
}
