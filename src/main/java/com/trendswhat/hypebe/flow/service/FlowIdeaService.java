package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
	private final VideoConversation conversation;
	private final IdeaUsage usage;

	FlowIdeaService(FlowRepository flows, TourismIdeaGenerator generator, CityPromotionCatalog cityPromotions,
			Optional<OpenAiIdeaPlanner> studioPlanner, TravelDestinations destinations,
			VideoConversation conversation, IdeaUsage usage) {
		this.conversation = conversation;
		this.usage = usage;
		this.destinations = destinations;
		this.studioPlanner = studioPlanner;
		this.flows = flows;
		this.generator = generator;
		this.cityPromotions = cityPromotions;
	}

	private void requireDestination(String prompt) {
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

	@Transactional
	public PlanningThread plan(UUID id, long owner, String previous, String message, int count, PlanningThread.Progress progress) {
		var start = System.nanoTime();
		var flow = flows.lockForGeneration(id, owner)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (studioPlanner.isPresent() || flows.hasStudio(id))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		var turns = new ArrayList<PlanningThread.Turn>();
		boolean general = flow.thread() != null && flow.thread().general();
		if (flow.thread() != null) turns.addAll(flow.thread().turns());
		else if (flow.ideas() != null)
			turns.add(new PlanningThread.Turn(flow.prompt(), "", List.of(), flow.ideas(), 0));
		var text = message.isEmpty() ? previous : message;
		// Recover a committed turn if its last SSE event was lost.
		if (turns.size() == count + 1 && turns.getLast().message().equals(text))
			return new PlanningThread(turns, flow.prompt(), general);
		if (!flow.prompt().equals(previous) || turns.size() != count || (count > 0 && message.isEmpty()))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		usage.reserve(owner);
		var reply = conversation.respond(turns, text, progress);
		var topic = flow.prompt();
		var prior = flow.ideas() == null ? List.<FlowIdeas.Idea>of() : flow.ideas();
		FlowIdeas result = null;
		if (reply.action() != VideoConversation.Action.CHAT) {
			topic = reply.topic().strip();
			general = reply.action() != VideoConversation.Action.TRAVEL || !registered(topic);
			result = general ? generator.general(topic, prior, progress)
					: generator.generate(topic, owner, progress, prior, text);
		}
		turns.add(new PlanningThread.Turn(text, reply.answer(), progress.steps, result == null ? List.of() : result.ideas(),
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
		var thread = new PlanningThread(turns, topic, general);
		if (result == null && !prior.isEmpty()) result = new FlowIdeas(prior);
		flows.saveThread(id, owner, topic, result, thread);
		return thread;
	}

	private boolean registered(String topic) {
		try {
			return destinations.resolve(topic).isPresent();
		} catch (TravelDestinations.Required unsupported) {
			return false;
		}
	}

	public FlowRepository.Flow forDisplay(FlowRepository.Flow flow) {
		// The existing idea request persists the replacement while holding the flow's lock.
		return upgrade(flow).isEmpty() ? flow : new FlowRepository.Flow(flow.prompt(), null);
	}

	private Optional<FlowIdeas> upgrade(FlowRepository.Flow flow) {
		// Never rewrite saved work or charge for a refresh of earlier studio cards.
		if (studioPlanner.isPresent() || flow.thread() != null) return Optional.empty();
		return flow.ideas() != null && flow.ideas().stream().allMatch(idea -> idea.itinerary().isEmpty())
				? cityPromotions.ideasFor(flow.prompt()) : Optional.empty();
	}
}
