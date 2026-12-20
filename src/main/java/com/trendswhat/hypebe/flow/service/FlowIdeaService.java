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
	private final Optional<OpenAiIdeaPlanner> studioPlanner;
	private final TravelDestinations destinations;

	FlowIdeaService(FlowRepository flows, TourismIdeaGenerator generator, CityPromotionCatalog cityPromotions,
			Optional<OpenAiIdeaPlanner> studioPlanner, TravelDestinations destinations) {
		this.destinations = destinations;
		this.studioPlanner = studioPlanner;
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
		if (studioPlanner.isPresent() && TravelTheme.unsupported(TravelTheme.compact(prompt)) != null)
			requireDestination(prompt);
	}

	@Transactional
	public FlowIdeas getOrGenerate(UUID id, long ownerId) {
		var flow = flows.lockForGeneration(id, ownerId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var replacement = upgrade(flow);
		if (flow.ideas() != null && replacement.isEmpty()) return new FlowIdeas(flow.ideas());
		if (flows.hasStudio(id)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		requireDestination(flow.prompt());
		var result = replacement.orElseGet(() -> generator.generate(flow.prompt(), ownerId));
		flows.saveIdeas(id, ownerId, result);
		return result;
	}

	@Transactional
	public FlowIdeas addRecommendation(UUID id, long owner, int knownCount, String previous) {
		var flow = flows.lockForGeneration(id, owner)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var saved = flow.ideas();
		if (saved == null || !flow.prompt().equals(previous) || saved.size() < knownCount || knownCount < 3
				|| flows.hasStudio(id)) throw new ResponseStatusException(HttpStatus.CONFLICT);
		// A retry after a missed response or another tab's addition gets the cards already paid for.
		if (saved.size() > knownCount) return new FlowIdeas(saved);
		if (saved.size() >= FlowIdeas.MAX_IDEAS) throw new ResponseStatusException(HttpStatus.CONFLICT);
		requireDestination(flow.prompt());
		var planner = studioPlanner.orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
		var result = planner.plan(flow.prompt(), owner, saved);
		flows.saveIdeas(id, owner, result);
		return result;
	}

	public FlowRepository.Flow forDisplay(FlowRepository.Flow flow) {
		// The existing idea request persists the replacement while holding the flow's lock.
		return upgrade(flow).isEmpty() ? flow : new FlowRepository.Flow(flow.prompt(), null);
	}

	private Optional<FlowIdeas> upgrade(FlowRepository.Flow flow) {
		// Never rewrite saved work or charge for a refresh of earlier studio cards.
		if (studioPlanner.isPresent()) return Optional.empty();
		return flow.ideas() != null && flow.ideas().stream().allMatch(idea -> idea.itinerary().isEmpty())
				? cityPromotions.ideasFor(flow.prompt()) : Optional.empty();
	}
}
