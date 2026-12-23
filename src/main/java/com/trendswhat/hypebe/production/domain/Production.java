package com.trendswhat.hypebe.production.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.flow.domain.Flow;
import com.trendswhat.hypebe.flow.domain.FlowIdeas;
import com.trendswhat.hypebe.studio.domain.Studio;

/** One durable snapshot per flow. A claim executes exactly one stage. */
public final class Production {
	public enum Phase {
		PLAN, REFERENCES, REVIEW, VIDEO, POLL_VIDEO, DOWNLOAD, SUGGEST, MUSIC, SCORE, MIX, COMPLETE;
		public boolean automatic() { return this != REVIEW && this != MUSIC && this != COMPLETE; }
		public boolean readingVideo() { return this == POLL_VIDEO || this == DOWNLOAD; }
	}
	public record Scene(String title, String place, String prompt, boolean reference) {
		public Studio.Cut cut(int i) {
			return new Studio.Cut(title, place, prompt, "", "", null, i * 15, (i+1) * 15, false, null, true);
		}
	}
	public record Proposal(String summary, List<Scene> cuts) {}
	public record Music(String reason, String instrumental, String vocal) {}
	public record Revision(String message, String reply) {}
	public record Command(UUID revision, String action, String ideaId, List<String> prompts, String message,
			Studio.AudioMode mode, Boolean confirmed) {
		public boolean hasApproval() { return Boolean.TRUE.equals(confirmed); }
	}
	public UUID revision = UUID.randomUUID();
	public Phase phase = Phase.PLAN;
	public String error;
	public ProductionTasks parallel;
	public FlowIdeas.Idea idea;
	public boolean general;
	public String brief;
	public Proposal plan;
	public String instruction;
	public List<Revision> history = new ArrayList<>();
	public Studio.Photo[] photos = new Studio.Photo[2];
	public int index;
	public String interactionId;
	public String ticket;
	public int downloadPolls;
	public int downloadFailures;
	public Music music;
	public Studio.AudioMode mode;
	public String direction;
	public StudioAudio.Media score;

	public static Production start(Flow flow, String ideaId) {
		if (flow.ideas() == null) throw DomainException.conflict();
		var production = new Production();
		production.idea = flow.ideas().stream().filter(card -> card.id().equals(ideaId)).findFirst()
				.orElseThrow(DomainException::conflict);
		production.brief = flow.prompt();
		production.general = flow.thread() != null && flow.thread().general();
		return production;
	}

	public Studio.Selection selection() {
		return new Studio.Selection(idea.id(), idea.title(), idea.hook(), Studio.AudioMode.SILENT, idea.itinerary(), null, general);
	}

	public Studio.Script script() {
		return new Studio.Script(idea.title(), "", List.of(plan.cuts().get(0).cut(0), plan.cuts().get(1).cut(1)), null, false);
	}

	public boolean cutReady(int cut) {
		if (parallel != null) return cut >= 0 && cut < 2 && parallel.tasks[cut].phase == Phase.COMPLETE;
		return plan != null && cut >= 0 && cut < plan.cuts().size() && index > cut && phase != Phase.REFERENCES;
	}

	public boolean referenceMissing(int cut) {
		return plan.cuts().get(cut).reference() && photos[cut] == null && phase != Phase.PLAN && phase != Phase.REFERENCES;
	}

	public static String text(String value, int max) {
		if (value == null || value.isBlank() || value.length() > max) throw new IllegalArgumentException("Invalid content");
		return value.strip();
	}

	void editCut(String message) {
		var edits = new ArrayList<>(plan.cuts());
		var scene = edits.get(index);
		edits.set(index, new Scene(scene.title(), scene.place(), text(message, 1300), scene.reference()));
		plan = new Proposal(plan.summary(), edits);
	}

	void selectMusic(Command c) {
		mode = c.mode();
		direction = mode == Studio.AudioMode.SILENT ? "" : text(c.message(), 1200);
		phase = mode == Studio.AudioMode.SILENT ? Phase.MIX : Phase.SCORE;
	}

	public boolean requiresVideo() {
		return switch (phase) {
			case PLAN, REFERENCES, REVIEW, COMPLETE -> false;
			default -> true;
		};
	}

	public long deadline() {
		if (parallel != null) return parallel.deadline();
		if (!phase.automatic() || error != null) return Long.MAX_VALUE;
		return nextAttempt();
	}

	long nextAttempt() {
		boolean pending = phase == Phase.POLL_VIDEO || (phase == Phase.DOWNLOAD && (downloadPolls > 0 || downloadFailures > 0));
		return pending ? System.currentTimeMillis() + 4000 : 0;
	}

	public void apply(Command c) {
		if (!idea.id().equals(c.ideaId()) || !revision.equals(c.revision())) throw new IllegalStateException();
		if (parallel != null) {
			parallel.command(this, c);
			return;
		}
		if (error != null && c.hasApproval() && "finish".equals(c.action())
				&& (phase == Phase.SUGGEST || phase == Phase.SCORE) && c.mode() == Studio.AudioMode.SILENT) {
			mode = Studio.AudioMode.SILENT;
			direction = "";
			error = null;
			phase = Phase.MIX;
			return;
		}
		if ("retry".equals(c.action()) && error != null && c.hasApproval()) {
			if (phase == Phase.VIDEO && c.message() != null) {
				editCut(c.message());
			}
			if (phase.readingVideo()) {
				downloadPolls = 0;
				downloadFailures = 0;
			}
			error = null;
			return;
		}
		if (error != null) throw new IllegalStateException();
		if (phase == Phase.REVIEW && List.of("revise", "approve", "save").contains(c.action())) {
			if ("approve".equals(c.action()) && !c.hasApproval()) throw new IllegalStateException();
			if (c.prompts() == null || c.prompts().size() != 2) throw new IllegalArgumentException();
			var edits = new ArrayList<Scene>();
			for (int i = 0; i < 2; i++) {
				var scene = plan.cuts().get(i);
				edits.add(new Scene(scene.title(), scene.place(), text(c.prompts().get(i), 1300), scene.reference()));
			}
			plan = new Proposal(plan.summary(), edits);
			if ("save".equals(c.action())) return;
			if ("revise".equals(c.action())) {
				instruction = text(c.message(), 1000);
				phase = Phase.PLAN;
				return;
			}
			parallel = new ProductionTasks();
			parallel.summarize(this);
			return;
		}
		if (phase == Phase.MUSIC && "finish".equals(c.action()) && c.hasApproval() && c.mode() != null) {
			selectMusic(c);
			return;
		}
		throw new IllegalStateException();
	}
}
