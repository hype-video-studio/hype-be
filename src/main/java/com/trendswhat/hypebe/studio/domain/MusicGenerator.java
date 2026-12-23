package com.trendswhat.hypebe.studio.domain;

import java.math.BigDecimal;

public interface MusicGenerator extends GenerationProvider {
	default BigDecimal estimateUsd(int durationSeconds) { return null; }
	String submit(Studio.Script script, Studio.AudioMode mode);
}
