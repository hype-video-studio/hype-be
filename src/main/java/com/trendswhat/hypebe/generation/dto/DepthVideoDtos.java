package com.trendswhat.hypebe.generation.dto;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.generation.domain.DepthCamera;
import com.trendswhat.hypebe.studio.domain.PortraitCamera;
import com.trendswhat.hypebe.studio.domain.Studio;

public final class DepthVideoDtos {
	private DepthVideoDtos() {}

	public record Plan(String revision, List<Scene> cuts, String csrf) {}
	public record Scene(int index, String title, int seconds, boolean upload, boolean available) {}
	public record Result(UUID id, UUID projectId) {}
	public record FramingRequest(String revision, List<PortraitCamera.View> views) {
		public void verify(Studio.Job job) {
			PortraitCamera.verify(job, revision, views);
		}
	}
	public record Grid(int index, byte[] map) {}
	public record Request(String revision, DepthCamera.Path path, int strength, List<Grid> grids) {
		public void verify(Studio.Job job, boolean preview) {
			if (!job.generationRevision().equals(revision)) throw DomainException.conflict();
			var cuts = job.script().cuts();
			if (path == null || strength < 1 || strength > 3 || grids == null || grids.isEmpty()
					|| grids.size() > (preview ? 1 : cuts.size())) throw DomainException.invalid();
			int last = -1;
			for (var grid : grids) {
				if (grid == null || grid.index() <= last || grid.index() >= cuts.size() || grid.map() == null
						|| grid.map().length != DepthCamera.W * DepthCamera.H) throw DomainException.invalid();
				last = grid.index();
			}
		}
	}
}
