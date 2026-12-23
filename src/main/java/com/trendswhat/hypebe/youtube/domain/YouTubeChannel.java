package com.trendswhat.hypebe.youtube.domain;

import java.time.Instant;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;

public final class YouTubeChannel {
	public record Session(long owner, String sessionId) {}
	public record Proposal(UUID id, UUID flow, long revision, UUID pictureVersion, long timelineRevision,
			boolean burnCaptions) {}

	private final String title;
	private final String token;
	private final Instant expires;
	private Proposal pending;
	private Progress progress;

	public enum Stage { RENDERING, TRANSFERRING, CHECKING, COMPLETE, FAILED }
	public record Progress(UUID proposalId, Stage stage, String videoId) {}

	public synchronized Progress progress(UUID id) {
		if (progress == null || !progress.proposalId().equals(id)) throw DomainException.missing();
		return progress;
	}

	public synchronized void update(UUID id, Stage stage, String videoId) {
		if (progress != null && progress.proposalId().equals(id))
			progress = new Progress(id, stage, videoId);
	}

	public YouTubeChannel(String title, String token, Instant expires) {
		this.title = title;
		this.token = token;
		this.expires = expires;
	}

	public String title() { return title; }
	public String token() { return token; }
	public boolean expired() { return !Instant.now().plusSeconds(30).isBefore(expires); }
	public synchronized void propose(Proposal proposal) { pending = proposal; }

	// Only the latest proposal for this connected channel can be approved, exactly once.
	public synchronized Proposal claim(UUID flow, UUID id) {
		var proposal = pending;
		if (proposal == null || !proposal.id().equals(id) || !proposal.flow().equals(flow)
				|| (progress != null && progress.stage() != Stage.COMPLETE && progress.stage() != Stage.FAILED))
			throw DomainException.conflict();
		pending = null;
		progress = new Progress(id, Stage.RENDERING, null);
		return proposal;
	}
}
