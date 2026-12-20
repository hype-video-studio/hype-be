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
	private final Optional<LocalIdeaPlanner> local;
	private final TravelDestinations destinations;

	FlowIdeaService(FlowRepository flows, TourismIdeaGenerator generator, CityPromotionCatalog cityPromotions,
			Optional<LocalIdeaPlanner> local, TravelDestinations destinations) {
		this.destinations = destinations;
		this.local = local;
		this.flows = flows;
		this.generator = generator;
		this.cityPromotions = cityPromotions;
	}

	public void requireDestination(String prompt) {
		destinations.require(prompt);
	}

	// Old local business searches may have saved a generic city tour. Preserve the cards
	// and the project until the owner explicitly submits a revised topic.
	public void checkSavedTopic(String prompt) {
		if (local.isPresent() && TravelTheme.unsupported(TravelTheme.compact(prompt)) != null)
			requireDestination(prompt);
	}

	@Transactional
	public FlowIdeas getOrGenerate(UUID id, long ownerId) {
		var flow = flows.lockForGeneration(id, ownerId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var replacement = upgrade(flow);
		if (flow.ideas() != null && replacement.isEmpty()) return new FlowIdeas(flow.ideas());
		if (local.isEmpty()) requireDestination(flow.prompt());
		var result = replacement.orElseGet(() -> generator.generate(flow.prompt(), ownerId));
		flows.saveIdeas(id, ownerId, result);
		return result;
	}

	public FlowRepository.Flow forDisplay(FlowRepository.Flow flow) {
		// The existing idea request persists the replacement while holding the flow's lock.
		return upgrade(flow).isEmpty() ? flow : new FlowRepository.Flow(flow.prompt(), null);
	}

	private Optional<FlowIdeas> upgrade(FlowRepository.Flow flow) {
		if (local.isPresent()) {
			boolean oldTemplate = flow.ideas() != null && flow.ideas().stream().allMatch(i -> i.treatment() == null)
					&& flow.ideas().stream().anyMatch(i -> i.title().endsWith("여행의 첫인상"));
			return oldTemplate ? local.flatMap(planner -> planner.tryPlan(flow.prompt())) : Optional.empty();
		}
		return flow.ideas() != null && flow.ideas().stream().allMatch(idea -> idea.itinerary().isEmpty())
				? cityPromotions.ideasFor(flow.prompt()) : Optional.empty();
	}
}
