package com.trendswhat.hypebe.flow.service;

import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.dto.FlowDtos.RecentFlows;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import org.springframework.stereotype.Service;

@Service
public class FlowService {
	private static final int RECENT_PAGE_SIZE = 12;

	private final FlowRepository flows;
	private final FlowIdeaService ideas;

	public FlowService(FlowRepository flows, FlowIdeaService ideas) {
		this.flows = flows;
		this.ideas = ideas;
	}

	public RecentFlows recent(long owner, int page, boolean trash, String q) {
		if (page < 1) throw DomainException.invalid();
		var offset = (page - 1L) * RECENT_PAGE_SIZE;
		if (q.length() > 100) throw DomainException.invalid();
		boolean hasPendingVideo = !trash && page == 1 && flows.hasPendingVideo(owner);
		var items = !trash && q.isBlank() ? flows.findRecentByOwner(owner, RECENT_PAGE_SIZE + 1, offset)
				: flows.projects(owner, RECENT_PAGE_SIZE + 1, offset, trash, q.strip());
		boolean hasMore = items.size() > RECENT_PAGE_SIZE;
		return new RecentFlows(List.copyOf(items.subList(0, Math.min(items.size(), RECENT_PAGE_SIZE))), hasMore,
				hasPendingVideo);
	}

	public UUID create(long owner, String prompt, UUID requestId) {
		if (prompt == null || prompt.isBlank()) {
			throw DomainException.invalid();
		}
		var id = UUID.randomUUID();
		var topic = prompt.strip();
		if (requestId != null) {
			return flows.insertOnce(id, topic, owner, requestId);
		}
		flows.insert(id, topic, owner);
		return id;
	}

	public Flow get(UUID id, long owner) {
		return ideas.forDisplay(owned(id, owner));
	}

	public Flow owned(UUID id, long owner) {
		return flows.findByIdAndOwner(id, owner)
				.orElseThrow(DomainException::missing);
	}

	public void rename(UUID id, long owner, String name) {
		if (!flows.rename(id, owner, name.strip())) {
			throw DomainException.missing();
		}
	}

	public void revise(UUID id, long owner, String prompt, String previous) {
		if (!flows.revise(id, owner, prompt.strip(), previous)) {
			throw DomainException.conflict();
		}
	}

	public void restore(UUID id, long owner) {
		if (!flows.restore(id, owner)) throw DomainException.missing();
	}
}
