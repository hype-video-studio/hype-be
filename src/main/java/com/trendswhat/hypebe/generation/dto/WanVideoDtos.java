package com.trendswhat.hypebe.generation.dto;

import java.util.List;

import com.trendswhat.hypebe.generation.domain.WanDevice;
import com.trendswhat.hypebe.generation.domain.WanVideo.Scene;
import com.trendswhat.hypebe.generation.domain.WanVideo.Status;

public final class WanVideoDtos {
	private WanVideoDtos() {}

	public record Menu(String revision, List<Scene> cuts, WanDevice.Machine machine, Status latest, String csrf) {}
	public record Progress(Status latest) {}
}
