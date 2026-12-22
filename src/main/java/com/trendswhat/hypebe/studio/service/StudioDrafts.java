package com.trendswhat.hypebe.studio.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.ScriptGenerator;
import com.trendswhat.hypebe.studio.domain.SegmentPlanner;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.ShotSchedule;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Both workers use the same checked script submission and checkpoint before any photo work. */
public final class StudioDrafts {
	private static final Logger log = LoggerFactory.getLogger(StudioDrafts.class);

	private StudioDrafts() {}

	public static Studio.Script prepare(Studio.Job job, StudioProviders providers, StudioRepository jobs,
			StudioReferences references, TravelDestinations destinations, String nextPhase) {
		if ("SCRIPT_SUBMITTING".equals(job.errorCode())) {
			jobs.finish(job, Studio.Status.SCRIPT_FAILED, null, "SCRIPT_RESPONSE_UNCERTAIN", 0);
			return null;
		}
		try {
			if (!job.general()) destinations.require(job.prompt());
			if (job.localPipeline()) TravelBrief.checkDirection(job.selection().direction());
			if (!jobs.beginScriptSubmission(job)) return null;
			var provider = Studio.LOCAL_OPENAI.equals(job.scriptProvider()) ? "openai" : job.scriptProvider();
			var script = writeDraft(job, providers.script(provider), references);
			ProviderMedia.check(destinations, job, script);
			if (job.localPipeline()) script = MusicPresets.withPreset(script, job.selection());
			boolean saved = nextPhase == null ? jobs.checkpointScript(job, script) : jobs.checkpointScript(job, script, nextPhase);
			return saved ? script : null;
		} catch (RuntimeException ex) {
			log.warn("Script generation failed for flow {} ({})", job.id(), ex.getClass().getSimpleName());
			jobs.finish(job, Studio.Status.SCRIPT_FAILED, null, "SCRIPT_FAILED", 0);
			return null;
		}
	}

	private static Studio.Script writeDraft(Studio.Job job, ScriptGenerator writer, StudioReferences references) {
		if (writer == null || !writer.available()) throw new IllegalStateException("Script provider unavailable");
		var schedule = ShotSchedule.from(job.prompt(), job.selection());
		var sourcePhotos = new HashMap<String, ScriptGenerator.PhotoInput>();
		var draft = writer.generate(job.prompt(), job.selection(), () -> {
			// Resolve scheduled photos after the writer specifies each shot. An untimed snapshot could
			// otherwise delay the request, override the intended light or be reused across a time change.
			if (schedule.timed()) return List.of();
			var inputs = references.storyboardPhotos(job.id(), job.selection().itinerary());
			for (var input : inputs) sourcePhotos.put(input.place(), input);
			return inputs;
		});
		if (draft == null || draft.cuts() == null || draft.cuts().size() < Studio.MIN_CUTS || draft.cuts().size() > Studio.MAX_CUTS) {
			throw new IllegalArgumentException("Expected three to eight scenes");
		}
		var cuts = new ArrayList<Studio.Cut>();
		var durations = SegmentPlanner.durations(draft.cuts());
		var timing = schedule.withDraftTiming(draft.cuts());
		int start = 0;
		for (var proposed : draft.cuts()) {
			int index = cuts.size();
			int end = start + durations.get(index);
			var place = text(proposed.place(), 100);
			var title = text(proposed.title(), 60);
			var scene = text(proposed.scene(), 350);
			var motion = text(proposed.motion(), 550);
			var sceneLight = ShotLight.in(scene);
			var motionLight = ShotLight.in(motion);
			var light = timing.fallback(index, draft.cuts().size());
			if (!light.specified()) light = sceneLight.specified() ? sceneLight : motionLight;
			if (!light.specified()) light = ShotLight.in(title);
			if (light.specified() && light != sceneLight) {
				scene = text(sceneLight.specified() ? light.retime(scene, false) : light.label() + " · " + scene, 350);
			}
			if (light.specified() && light != motionLight) {
				motion = text(motionLight.specified() ? light.retime(motion, true) : light.promptCue() + " " + motion, 550);
			}
			var input = sourcePhotos.get(place);
			Studio.Photo photo = null;
			if (input != null && light.matchesReference(input)) photo = sourcePhotos.remove(place).photo();
			boolean continues = index > 0 && Boolean.TRUE.equals(proposed.continuePrevious())
					&& light.canContinueFrom(ShotLight.forCut(cuts.getLast()));
			cuts.add(new Studio.Cut(title, place, scene, motion,
					job.selection().audioMode() == Studio.AudioMode.VOCAL ? optionalText(proposed.lyric(), 100) : null,
					photo, start, end, continues, optionalText(proposed.placeEnglish(), 90)));
			start = end;
		}
		var destination = draft.destination();
		var name = destination == null ? null : optionalText(destination.name(), 36);
		var titleCard = name == null ? null : new Studio.Destination(name, optionalText(destination.english(), 60));
		return new Studio.Script(text(draft.title(), 100),
				job.selection().audioMode() != Studio.AudioMode.SILENT ? optionalText(draft.musicStyle(), 180) : null,
				cuts, titleCard);
	}

	private static String optionalText(String value, int max) {
		return value == null || value.isBlank() ? null : text(value, max);
	}

	private static String text(String value, int max) {
		if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing script text");
		var stripped = value.strip();
		if (stripped.length() <= max) return stripped;
		int end = Character.isHighSurrogate(stripped.charAt(max - 1)) ? max - 1 : max;
		return stripped.substring(0, end).stripTrailing();
	}
}
