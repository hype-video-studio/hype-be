package com.trendswhat.hypebe.studio;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Amounts are integer thousandths of a US dollar. No rounding per cut. */
final class ExternalVideoPlan {
	enum Tier {
		STANDARD("standard", "Kling 3.0 Standard", 84),
		PRO("pro", "Kling 3.0 Pro", 112);

		final String endpoint;
		final String label;
		final int rate;

		Tier(String tier, String label, int rate) {
			this.endpoint = "fal-ai/kling-video/v3/" + tier + "/image-to-video";
			this.label = label;
			this.rate = rate;
		}

		Option option() { return new Option(name(), label, rate, "https://fal.ai/models/" + endpoint); }
	}

	record Option(String id, String name, int usdMillisPerSecond, String pricingPage) {}
	record Cut(int index, String title, int seconds, int billableSeconds, String prompt, boolean upload) {}
	record Quote(String revision, String scriptRevision, List<Option> models, List<Cut> cuts, String unavailable) {}
	record Consent(UUID requestId, String revision, Tier model, List<Integer> cuts, int usdMillis, boolean confirmed,
			List<String> prompts) {
		Consent(UUID id, String revision, Tier model, List<Integer> cuts, int price, boolean confirmed) {
			this(id, revision, model, cuts, price, confirmed, null);
		}
	}
	record Snapshot(Consent consent, String prompt, Studio.Selection selection, Studio.Script script, String audioUpload,
			List<Cut> chosen) {}

	static Quote quote(Studio.Job job, StudioFiles files, UUID previous) {
		if (!job.canGenerateShots()) {
			return unavailable("STORYBOARD_ONLY");
		}
		var shots = job.script().cuts();
		if (shots.isEmpty() || shots.size() > Studio.MAX_CUTS ||
				shots.getFirst().startSecond() != 0 || shots.getLast().endSecond() != Studio.TOTAL_SECONDS)
			return unavailable("CHECK_LENGTH");
		var version = new StringBuilder("kling-3.0/image-to-video/audio-off/v1")
				.append('|').append(job.id()).append('|').append(job.generationRevision())
				.append('|').append(job.audioUpload()).append('|').append(job.selection().audioMode())
				.append('|').append(previous);
		var models = Arrays.stream(Tier.values()).map(Tier::option).toList();
		version.append('|').append(models);
		var cuts = new ArrayList<Cut>();
		for (int i = 0; i < shots.size(); i++) {
			var cut = shots.get(i);
			if (cut.photo() == null || !Files.isRegularFile(files.photo(job.id(), i, cut.photo())))
				return unavailable("MISSING_PHOTO");
			int seconds = cut.endSecond() - cut.startSecond();
			if (seconds < 1 || seconds > Studio.TOTAL_SECONDS || (i > 0 && shots.get(i - 1).endSecond() != cut.startSecond()))
				return unavailable("CHECK_LENGTH");
			var fingerprint = files.photoFingerprint(job.id(), i, cut.photo());
			if (fingerprint == null) return unavailable("MISSING_PHOTO");
			// Import descriptions contain local file names. Keep them out of the external model input.
			String prompt = job.script().titleCaptions() != null || cut.photo().url().startsWith("urn:hype:sample:")
					? "Vertical 9:16 video. Subtle natural movement based on the reference, with a slow camera push. "
					  + "Preserve the original layout, geometry, subjects and lighting. No text or overlays."
					: prompt(cut);
			version.append('|').append(fingerprint).append('|').append(Studio.digest(prompt.getBytes(StandardCharsets.UTF_8)));
			cuts.add(new Cut(i, cut.title(), seconds, Math.clamp(seconds, 3, 15), prompt, cut.photo().origin() == Studio.PhotoOrigin.UPLOAD));
		}
		return new Quote(Studio.digest(version.toString().getBytes(StandardCharsets.UTF_8)), job.generationRevision(), models, List.copyOf(cuts), null);
	}

	static String prompt(Studio.Cut cut) {
		return "Vertical 9:16 travel film. Preserve the actual location, buildings and layout of the first frame. "
				+ "Realistic continuous motion and lighting. No titles, watermarks or text.\n"
				+ "Location: " + cut.place() + "\nScene: " + cut.scene() + "\nCamera: " + cut.motion();
	}

	static Snapshot approve(Studio.Job job, Consent approval, Quote quote) {
		if (approval.requestId() == null || approval.model() == null || !approval.confirmed() ||
				quote.revision() == null || !quote.revision().equals(approval.revision()) ||
				approval.cuts() == null || approval.cuts().isEmpty() || approval.cuts().size() > quote.cuts().size())
			throw conflict();
		var selected = quote.cuts().stream().filter(c -> approval.cuts().contains(c.index())).toList();
		// Comparing the complete ordered list rejects duplicates, invalid and reordered indexes.
		if (!selected.stream().map(Cut::index).toList().equals(approval.cuts())) throw conflict();
		int billable = selected.stream().mapToInt(Cut::billableSeconds).sum();
		if (approval.usdMillis() != billable * approval.model().rate) throw conflict();
		// Instructions are the only editable part of the provider payload. Keep timing and
		// inputs server-owned, and freeze the text shown in the last confirmation screen.
		if (approval.prompts() != null) {
			if (approval.prompts().size() != selected.size()) throw conflict();
			var customized = new ArrayList<Cut>();
			for (int i = 0; i < selected.size(); i++) {
				var prompt = approval.prompts().get(i);
				if (prompt == null || prompt.isBlank() || prompt.length() > 1500
						|| prompt.chars().anyMatch(c -> c != '\n' && c != '\t' && Character.isISOControl(c))) throw conflict();
				var c = selected.get(i);
				customized.add(new Cut(c.index(), c.title(), c.seconds(), c.billableSeconds(), prompt, c.upload()));
			}
			selected = List.copyOf(customized);
		}
		return new Snapshot(approval, job.prompt(), job.selection(), job.script(), job.audioUpload(), selected);
	}

	static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }
	private static Quote unavailable(String code) { return new Quote(null, null, List.of(), List.of(), code); }
	private ExternalVideoPlan() {}
}
