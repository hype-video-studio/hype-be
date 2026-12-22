package com.trendswhat.hypebe.studio.service;

import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.domain.TravelBrief;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelDestinations;
import com.trendswhat.hypebe.studio.domain.MusicPresets;
import com.trendswhat.hypebe.studio.domain.ShotLight;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.dto.ScriptDtos;
import com.trendswhat.hypebe.studio.dto.StudioDtos;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.stereotype.Service;

import static com.trendswhat.hypebe.studio.domain.Studio.Status.*;

@Service
public class StudioScriptService {
	private final StudioRepository jobs;
	private final FlowRepository flows;
	private final StudioProviders providers;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;
	private final StudioQueries queries;

	public StudioScriptService(StudioRepository jobs, FlowRepository flows,
			StudioProviders providers, StudioReferences references, Optional<LocalStoryboards> local,
			TravelDestinations destinations, StudioQueries queries) {
		this.jobs = jobs;
		this.flows = flows;
		this.providers = providers;
		this.references = references;
		this.local = local.orElse(null);
		this.destinations = destinations;
		this.queries = queries;
	}

	public StudioDtos.View script(UUID id, long owner, Studio.Selection selection, String writer) {
		// A stale tab requesting the old template (or omitting the provider) must not incur a charge.
		if (local != null ? !"openai".equals(writer) : writer != null)
			throw DomainException.invalid();
		var job = queries.load(id, owner);
		if (job.status() == null || job.status() == SCRIPT_FAILED) {
			if (local != null) {
				TravelBrief.checkDirection(selection.direction());
				destinations.require(job.prompt());
				if (selection.audioMode() == Studio.AudioMode.VOCAL
						|| (selection.audioMode() == Studio.AudioMode.INSTRUMENTAL && !local.instrumentalAvailable()))
					throw DomainException.unavailable();
				if (!queries.openAiAvailable()) throw DomainException.unavailable();
			}
			var flow = flows.findByIdAndOwner(id, owner).orElseThrow(DomainException::missing);
			// The saved conversation determines the production path, never the submitted flag.
			boolean general = local == null && flow.thread() != null && flow.thread().general();
			if (local == null && !general) destinations.require(job.prompt());
			var selected = selection.savedCard(flow.ideas());
			var route = local == null ? selected.itinerary() : Studio.approvedRoute(selected, selection.itinerary());
			var verifiedSelection = new Studio.Selection(selected.id(), selected.title(), selected.hook(),
					selection.audioMode(), route, selection.direction(), general);
			var generator = local == null ? providers.script() : providers.script("openai");
			if (generator == null || !generator.available()) throw DomainException.unavailable();
			switch (jobs.requestScript(id, owner, verifiedSelection, local == null ? generator.id() : Studio.LOCAL_OPENAI)) {
				case LIMIT_REACHED -> throw DomainException.limitReached();
				case MISSING -> throw DomainException.missing();
				default -> {
					// The same project request can be replayed without claiming another daily slot.
				}
			}
			job = queries.load(id, owner);
		}
		return queries.view(job);
	}

	public StudioDtos.View editScript(UUID id, long owner, ScriptDtos.ScriptEdit edit) {
		var job = queries.load(id, owner);
		if (!job.scriptEditable() || !edit.revision().equals(job.scriptRevision())) {
			throw DomainException.conflict();
		}
		if (edit.cuts().size() != job.script().cuts().size()) {
			throw DomainException.processingFailed();
		}
		var cuts = new ArrayList<Studio.Cut>();
		for (int index = 0; index < edit.cuts().size(); index++) {
			var change = edit.cuts().get(index);
			var saved = job.script().cuts().get(index);
			var place = change.place().strip();
			if (!job.general() && !place.equals(saved.place()) && !place.contains(saved.place())
					&& (change.scene().contains(saved.place()) || change.motion().contains(saved.place()))) {
				throw DomainException.processingFailed();
			}
			var photo = job.general() || place.equals(saved.place()) || (saved.photo() != null && saved.photo().origin() == Studio.PhotoOrigin.UPLOAD)
					? saved.photo() : null;
			var lyric = job.selection().audioMode() == Studio.AudioMode.VOCAL ? optionalText(change.lyric()) : null;
			boolean connected = index > 0 && Objects.requireNonNullElse(change.continuePrevious(), saved.continuePrevious());
			var cut = new Studio.Cut(change.title().strip(), place, change.scene().strip(), change.motion().strip(),
					lyric, photo, saved.startSecond(), saved.endSecond(), connected,
					place.equals(saved.place()) ? saved.placeEnglish() : null);
			if (connected && !saved.continuePrevious() && cut.continuesMotionFrom(cuts.getLast()))
				cut = cut.withPhoto(null);
			// Relight a newly directed scene, without changing a user's photo or charging on a simple retitle.
			if (local != null && local.lookupEnabled() && photo != null && !photo.pinned()
					&& (!saved.scene().equals(cut.scene()) || !saved.motion().equals(cut.motion()))
					&& ShotLight.forCut(cut).specified() && ShotLight.forCut(cut) != ShotLight.forCut(saved)) {
				cut = cut.withPhoto(null);
			}
			cuts.add(cut);
		}
		var musicStyle = job.selection().audioMode() == Studio.AudioMode.SILENT ? null : optionalText(edit.musicStyle());
		var updated = new Studio.Script(edit.title().strip(), musicStyle, cuts, job.script().destination());
		if (local == null) ProviderMedia.check(destinations, job, updated);
		if (local != null && job.selection().audioMode() == Studio.AudioMode.INSTRUMENTAL && !MusicPresets.supports(musicStyle))
			throw DomainException.processingFailed();
		var script = job.general() ? updated : local == null ? references.resolve(id, updated) : local.resolve(id, updated);
		return save(job, owner, script);
	}

	public StudioDtos.View reorderScript(UUID id, long owner, ScriptDtos.ScriptOrder edit) {
		var job = queries.load(id, owner);
		if (!job.scriptEditable() || !edit.revision().equals(job.scriptRevision())) {
			throw DomainException.conflict();
		}
		Studio.Script script;
		try {
			script = job.script().reorder(edit.order()).clearDisconnectedPhotoReuse();
		} catch (IllegalArgumentException invalid) {
			throw DomainException.processingFailed();
		}
		if (script.equals(job.script())) return queries.view(job);
		if (local != null) script = local.resolve(id, script);
		return save(job, owner, script);
	}

	private StudioDtos.View save(Studio.Job job, long owner, Studio.Script script) {
		boolean pendingPhotos = job.needsPhotoWork(script, local != null);
		boolean saved = pendingPhotos ? jobs.updateScriptAndPrepare(job, owner, script) : jobs.updateScript(job, owner, script);
		if (!saved) throw DomainException.conflict();
		return queries.view(job.id(), owner);
	}

	private static String optionalText(String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}
}
