package com.trendswhat.hypebe.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.trendswhat.hypebe.flow.service.FlowIdeas;

/** One durable snapshot per flow. A claim executes exactly one stage. */
final class Production {
	enum Phase {
		PLAN, REFERENCES, REVIEW, VIDEO, POLL_VIDEO, DOWNLOAD, SUGGEST, MUSIC, SCORE, MIX, COMPLETE;
		boolean automatic() { return this != REVIEW && this != MUSIC && this != COMPLETE; }
		boolean readingVideo() { return this == POLL_VIDEO || this == DOWNLOAD; }
	}
	record Scene(String title, String place, String prompt, boolean reference) {
		Studio.Cut cut(int i) {
			return new Studio.Cut(title, place, prompt, "", "", null, i * 15, (i+1) * 15, false, null, true);
		}
	}
	record Proposal(String summary, List<Scene> cuts) {}
	record Music(String reason, String instrumental, String vocal) {}
	record Revision(String message, String reply) {}
	record Command(UUID revision, String action, String ideaId, List<String> prompts, String message,
			Studio.AudioMode mode, Boolean confirmed) {
		boolean hasApproval() { return Boolean.TRUE.equals(confirmed); }
	}
	record Card(String title, String prompt, String credit, String sourceUrl, String license, String hash,
			boolean missingReference, boolean ready) {}
	record View(String ideaId, UUID revision, Phase phase, String error, int index, String summary, List<Card> cuts,
			List<Revision> history, String instruction, Music music, Studio.AudioMode mode, String direction, boolean scored) {}

	public UUID revision = UUID.randomUUID();
	public Phase phase = Phase.PLAN;
	public String error;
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

	Studio.Selection selection() {
		return new Studio.Selection(idea.id(), idea.title(), idea.hook(), Studio.AudioMode.SILENT, idea.itinerary(), null, general);
	}

	Studio.Script script() {
		return new Studio.Script(idea.title(), "", List.of(plan.cuts().get(0).cut(0), plan.cuts().get(1).cut(1)), null, false);
	}

	View view() {
		var cards = new ArrayList<Card>();
		if (plan != null) for (int i = 0; i < 2; i++) {
			var scene = plan.cuts().get(i);
			var photo = photos[i];
			cards.add(new Card(scene.title(), scene.prompt(), photo == null ? null :
					photo.origin() == Studio.PhotoOrigin.AI ? "AI 생성" : photo.credit() == null ? "관광 사진" : photo.credit(),
					photo == null || photo.sourceUrl() == null || !photo.sourceUrl().startsWith("https://") ? null : photo.sourceUrl(),
					photo == null ? null : photo.license(), photo == null ? null : photo.contentHash(),
					scene.reference() && photo == null && phase != Phase.PLAN && phase != Phase.REFERENCES,
					index > i && phase != Phase.REFERENCES));
		}
		return new View(idea.id(), revision, phase, error, index, plan == null ? null : plan.summary(), cards,
				history, instruction, music, mode, direction, score != null);
	}

	static String text(String value, int max) {
		if (value == null || value.isBlank() || value.length() > max) throw new IllegalArgumentException("Invalid content");
		return value.strip();
	}

	void apply(Command c) {
		if (!idea.id().equals(c.ideaId()) || !revision.equals(c.revision())) throw new IllegalStateException();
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
				var edits = new ArrayList<>(plan.cuts());
				var scene = edits.get(index);
				edits.set(index, new Scene(scene.title(), scene.place(), text(c.message(), 1300), scene.reference()));
				plan = new Proposal(plan.summary(), edits);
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
			phase = Phase.VIDEO;
			return;
		}
		if (phase == Phase.MUSIC && "finish".equals(c.action()) && c.hasApproval() && c.mode() != null) {
			mode = c.mode();
			direction = mode == Studio.AudioMode.SILENT ? "" : text(c.message(), 1200);
			phase = mode == Studio.AudioMode.SILENT ? Phase.MIX : Phase.SCORE;
			return;
		}
		throw new IllegalStateException();
	}
}
