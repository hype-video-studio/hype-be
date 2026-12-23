package com.trendswhat.hypebe.studio.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.Studio;

/** Applies only to the server-funded queue, never to the local timeline or local renderer. */
public final class ProviderMedia {
	public static final class Unsupported extends RuntimeException {}

	private ProviderMedia() {}

	public static void check(TravelDestinations destinations, Studio.Job job, Studio.Script script) {
		if (!job.general()) check(destinations, job.prompt(), script);
	}

	static void check(TravelDestinations destinations, String topic, Studio.Script script) {
		destinations.require(topic);
		for (var cut : script.cuts()) {
			destinations.place(cut.place());
			if (!TravelBrief.allowed(cut.title()) || !TravelBrief.allowed(cut.scene())
					|| !TravelBrief.allowed(cut.motion()) || !TravelBrief.allowed(cut.lyric())) throw new Unsupported();
		}
		if (!TravelBrief.allowed(script.musicStyle()) || !TravelBrief.allowed(script.title())) throw new Unsupported();
	}

	public static void checkImages(Studio.Script script) {
		for (var cut : script.cuts()) {
			var photo = cut.photo();
			if (photo == null || photo.url() == null) throw new Unsupported();
			if (photo.origin() == Studio.PhotoOrigin.AI && photo.url().startsWith("urn:hype:reference:AI:")) continue;
			if (!publicPhoto(photo)) throw new Unsupported();
		}
	}

	static boolean publicPhoto(Studio.Photo photo) {
		return photo != null && photo.origin() == null && photo.url() != null && PlacePhotos.allowedDownload(photo.url());
	}

	// Reordering is permitted. Free-form edits are never used as model prompts.
	// A legacy project without a provider draft uses the same fixed cue vocabulary.
	static Studio.Script project(Studio.Script script, Studio.Script original, boolean vocal) {
		return project(script, original, vocal, false);
	}

	public static Studio.Script project(Studio.Script script, Studio.Script original, boolean vocal, boolean general) {
		var source = original == null ? List.<Studio.Cut>of() : original.cuts();
		var cuts = new ArrayList<Studio.Cut>();
		for (var cut : script.cuts()) {
			var atPlace = source.stream().filter(c -> c.place().equals(cut.place())).toList();
			if (vocal && cut.lyric() != null && !cut.lyric().isBlank()
					&& atPlace.stream().noneMatch(c -> cut.lyric().equals(c.lyric()))) throw new Unsupported();
			String scene = atPlace.stream().anyMatch(c -> cut.scene().equals(c.scene())) ? cut.scene()
					: (general ? "Cinematic close-up" : "Travel view of " + cut.place()) + ". Framing: " + TravelBrief.cues(cut.scene());
			String motion = atPlace.stream().anyMatch(c -> cut.motion().equals(c.motion())) ? cut.motion()
					: "Natural camera movement preserving the scene. Cues: " + TravelBrief.cues(cut.motion());
			cuts.add(new Studio.Cut(cut.place(), cut.place(), scene, motion, vocal ? cut.lyric() : null,
					cut.photo(), cut.startSecond(), cut.endSecond(), cut.continuePrevious()));
		}
		String style = original != null && Objects.equals(original.musicStyle(), script.musicStyle()) ? original.musicStyle()
				: "Cinematic soundtrack. Mood: " + TravelBrief.cues(script.musicStyle());
		return new Studio.Script(general ? "Short film" : "Korean travel film", style, List.copyOf(cuts));
	}
}
