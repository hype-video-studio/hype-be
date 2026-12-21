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
		if (saved == null || !flow.prompt().equals(previous) || saved.size() < knownCount || knownCount < 1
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
			return flow.thread() != null ? flow.thread() : new PlanningThread(turns, flow.prompt(), general);
		if (!flow.prompt().equals(previous) || turns.size() != count || (count > 0 && message.isEmpty()))
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		usage.reserve(owner);
		var reply = conversation.respond(List.copyOf(turns), text, progress);
		var pending = reply.action() == VideoConversation.Action.CHAT ? null :
				new PlanningThread.Pending(reply.topic().strip(), reply.action() != VideoConversation.Action.TRAVEL,
						reply.action() == VideoConversation.Action.RESEARCH);
		turns.add(new PlanningThread.Turn(text, reply.answer(), List.copyOf(progress.steps), List.of(),
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
		// Commit the reply independently. Keep the last selectable cards tied to their original topic.
		var thread = new PlanningThread(turns, flow.prompt(), general, pending);
		flows.saveThread(id, owner, flow.prompt(), flow.ideas() == null ? null : new FlowIdeas(flow.ideas()), thread);
		return thread;
	}

	@Transactional
	public PlanningThread completePitches(UUID id, long owner, PlanningThread checkpoint, PlanningThread.Progress progress) {
		var start = System.nanoTime();
		var flow = flows.lockForGeneration(id, owner)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (!checkpoint.equals(flow.thread()) || flows.hasStudio(id) || checkpoint.pending() == null)
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		var turns = new ArrayList<>(checkpoint.turns());
		var last = turns.removeLast();
		var topic = checkpoint.pending().brief();
		boolean general = checkpoint.pending().general() || !registered(topic);
		var prior = flow.ideas() == null ? List.<FlowIdeas.Idea>of() : flow.ideas();
		boolean research = !checkpoint.pending().general() || Boolean.TRUE.equals(checkpoint.pending().research());
		var cards = general ? generator.general(topic, prior, progress, research)
				: generator.generate(topic, owner, progress, prior, last.message());
		turns.add(new PlanningThread.Turn(last.message(), last.answer(), List.copyOf(progress.steps), cards.ideas(),
				last.elapsedMs() + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
		var result = new PlanningThread(turns, topic, general);
		flows.saveThread(id, owner, topic, cards, result);
		return result;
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
