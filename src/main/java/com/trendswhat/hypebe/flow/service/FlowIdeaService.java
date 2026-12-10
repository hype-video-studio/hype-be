package com.trendswhat.hypebe.flow.service;

import java.util.Optional;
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
	private final CityPromotionCatalog cityPromotions;

	FlowIdeaService(FlowRepository flows, TourismIdeaGenerator generator, CityPromotionCatalog cityPromotions) {
		this.flows = flows;
		this.generator = generator;
		this.cityPromotions = cityPromotions;
	}

	@Transactional
	public FlowIdeas getOrGenerate(UUID id, long ownerId) {
		var flow = flows.lockForGeneration(id, ownerId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var replacement = upgrade(flow);
		if (flow.ideas() != null && replacement.isEmpty()) return new FlowIdeas(flow.ideas());
		var result = replacement.orElseGet(() -> generator.generate(flow.prompt()));
		flows.saveIdeas(id, ownerId, result);
		return result;
	}

	public FlowRepository.Flow forDisplay(FlowRepository.Flow flow) {
		// The existing idea request persists the replacement while holding the flow's lock.
		return upgrade(flow).isEmpty() ? flow : new FlowRepository.Flow(flow.prompt(), null);
	}

	private Optional<FlowIdeas> upgrade(FlowRepository.Flow flow) {
		return flow.ideas() != null && flow.ideas().stream().allMatch(idea -> idea.itinerary().isEmpty())
				? cityPromotions.ideasFor(flow.prompt()) : Optional.empty();
	}
}
