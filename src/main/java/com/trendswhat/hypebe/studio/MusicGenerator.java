package com.trendswhat.hypebe.studio;

interface MusicGenerator extends GenerationProvider {
	String submit(Studio.Script script, Studio.AudioMode mode);
}
