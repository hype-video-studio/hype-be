package com.trendswhat.hypebe.studio;

interface ScriptGenerator {
	String id();
	boolean available();

	Studio.Draft generate(String topic, Studio.Selection selection);
}
