package com.trendswhat.hypebe.studio;

interface ScriptGenerator {
	boolean available();

	Studio.Draft generate(String topic, Studio.Selection selection);
}
