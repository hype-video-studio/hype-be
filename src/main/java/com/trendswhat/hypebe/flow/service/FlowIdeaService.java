package com.trendswhat.hypebe.flow.service;

import java.util.UUID;

import com.trendswhat.hypebe.flow.repository.FlowRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class FlowIdeaService {
	private final FlowRepository flows;
	private final TourismIdeaGenerator generator;

	FlowIdeaService(FlowRepository flows, TourismIdeaGenerator generator) {
		this.flows = flows;
		this.generator = generator;
	}

	@Transactional
	public FlowIdeas getOrGenerate(UUID id, long ownerId) {
		var flow = flows.lockForGeneration(id, ownerId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (flow.ideas() != null) return new FlowIdeas(flow.ideas());
		var result = generator.generate(flow.prompt());
		flows.saveIdeas(id, ownerId, result);
		return result;
	}
}
