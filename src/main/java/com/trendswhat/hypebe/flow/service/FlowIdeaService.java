package com.trendswhat.hypebe.flow.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.flow.domain.PlanningThread;
import com.trendswhat.hypebe.flow.domain.TravelDestination;
import com.trendswhat.hypebe.flow.domain.TravelTheme;
import com.trendswhat.hypebe.flow.repository.CityPromotionCatalog;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
				.orElseThrow(DomainException::missing);
		var replacement = upgrade(flow);
		if (flow.ideas() != null && replacement.isEmpty()) return new FlowIdeas(flow.ideas());
		if (flows.hasStudio(id)) throw DomainException.conflict();
		requireDestination(flow.prompt());
		var result = replacement.orElseGet(() -> generator.generate(flow.prompt(), ownerId));
		flows.saveIdeas(id, ownerId, result);
		return result;
	}

	@Transactional
	public FlowIdeas addRecommendation(UUID id, long owner, int knownCount, String previous) {
		var flow = flows.lockForGeneration(id, owner)
				.orElseThrow(DomainException::missing);
		var saved = flow.ideas();
		if (saved == null || !flow.prompt().equals(previous) || saved.size() < knownCount || knownCount < 1
				|| flows.hasStudio(id)) throw DomainException.conflict();
		// A retry after a missed response or another tab's addition gets the cards already paid for.
		if (saved.size() > knownCount) return new FlowIdeas(saved);
		if (saved.size() >= FlowIdeas.MAX_IDEAS) throw DomainException.conflict();
		requireDestination(flow.prompt());
		var planner = studioPlanner.orElseThrow(DomainException::unavailable);
		var result = planner.plan(flow.prompt(), owner, saved);
		flows.saveIdeas(id, owner, result);
		return result;
	}

	public PlanningThread plan(UUID id, long owner, String previous, String message, int count, PlanningProgress progress) {
		var start = System.nanoTime();
		var token = UUID.randomUUID();
		var flow = flows.claimPlanning(id, owner, token);
		boolean saved = false;
		try {
			if (studioPlanner.isPresent())
				throw DomainException.conflict();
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
				throw DomainException.conflict();
			usage.reserve(owner);
			var reply = conversation.respond(List.copyOf(turns), text, progress);
			boolean restyle = reply.action() == VideoConversation.Action.RESTYLE && flow.ideas() != null
					&& !flow.ideas().isEmpty() && flow.ideas().size() <= 3;
			var pending = reply.action() == VideoConversation.Action.CHAT ? null :
					new PlanningThread.Pending(reply.topic().strip(), restyle ? general : reply.action() != VideoConversation.Action.TRAVEL,
							reply.action() == VideoConversation.Action.RESEARCH || (!restyle && reply.action() == VideoConversation.Action.RESTYLE), restyle);
			turns.add(new PlanningThread.Turn(text, reply.answer(), List.copyOf(progress.steps), List.of(),
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
			// Commit the reply independently. Keep the last selectable cards tied to their original topic.
			var thread = new PlanningThread(turns, flow.prompt(), general, pending);
			flows.saveThread(id, owner, flow.prompt(), flow.ideas() == null ? null : new FlowIdeas(flow.ideas()), thread, token);
			saved = true;
			return thread;
		} finally {
			if (!saved) flows.releasePlanning(id, token);
		}
	}

	public PlanningThread completePitches(UUID id, long owner, PlanningThread checkpoint, PlanningProgress progress) {
		var start = System.nanoTime();
		var token = UUID.randomUUID();
		var flow = flows.claimPlanning(id, owner, token);
		boolean saved = false;
		try {
			if (!checkpoint.equals(flow.thread()) || checkpoint.pending() == null)
				throw DomainException.conflict();
			var turns = new ArrayList<>(checkpoint.turns());
			var last = turns.removeLast();
			var topic = checkpoint.pending().brief();
			boolean restyle = Boolean.TRUE.equals(checkpoint.pending().restyle());
			boolean general = checkpoint.pending().general() || (!restyle && !registered(topic));
			var prior = flow.ideas() == null ? List.<FlowIdeas.Idea>of() : flow.ideas();
			boolean research = !checkpoint.pending().general() || Boolean.TRUE.equals(checkpoint.pending().research());
			var cards = restyle ? generator.restyle(topic, prior, progress)
					: general ? generator.general(topic, prior, progress, research)
					: generator.generate(topic, owner, progress, prior, last.message());
			turns.add(new PlanningThread.Turn(last.message(), last.answer(), List.copyOf(progress.steps), cards.ideas(),
					last.elapsedMs() + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
			var result = new PlanningThread(turns, topic, general);
			flows.saveThread(id, owner, topic, cards, result, token);
			saved = true;
			return result;
		} finally {
			if (!saved) flows.releasePlanning(id, token);
		}
	}

	private boolean registered(String topic) {
		try {
			return destinations.resolve(topic).isPresent();
		} catch (TravelDestination.Required unsupported) {
			return false;
		}
	}

	public Flow forDisplay(Flow flow) {
		// The existing idea request persists the replacement while holding the flow's lock.
		return upgrade(flow).isEmpty() ? flow : new Flow(flow.prompt(), null);
	}

	private Optional<FlowIdeas> upgrade(Flow flow) {
		// Never rewrite saved work or charge for a refresh of earlier studio cards.
		if (studioPlanner.isPresent() || flow.thread() != null) return Optional.empty();
		return flow.ideas() != null && flow.ideas().stream().allMatch(idea -> idea.itinerary().isEmpty())
				? cityPromotions.ideasFor(flow.prompt()) : Optional.empty();
	}
}
