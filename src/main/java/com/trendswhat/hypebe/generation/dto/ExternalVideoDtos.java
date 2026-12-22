package com.trendswhat.hypebe.generation.dto;

import com.trendswhat.hypebe.generation.domain.ExternalVideo.Status;
import com.trendswhat.hypebe.generation.domain.ExternalVideoPlan;

public final class ExternalVideoDtos {
	private ExternalVideoDtos() {}

	public record MenuView(ExternalVideoPlan.Quote quote, Status latest, String csrf) {}
	public record Step(long version, String approval, int usdMillis, boolean confirmed) {}
}
