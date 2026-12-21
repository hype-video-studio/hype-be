package com.trendswhat.hypebe.studio;

import java.security.Principal;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import jakarta.validation.Valid;

import com.trendswhat.hypebe.auth.repository.Users;
import com.trendswhat.hypebe.flow.repository.FlowRepository;
import com.trendswhat.hypebe.flow.service.TravelBrief;
import com.trendswhat.hypebe.flow.service.TravelDestinations;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static com.trendswhat.hypebe.studio.Studio.Status.*;

@RestController
@RequestMapping("/api/flows/{id}/studio")
class StudioScriptController {
	private final StudioRepository jobs;
	private final Users users;
	private final FlowRepository flows;
	private final StudioProviders providers;
	private final StudioReferences references;
	private final LocalStoryboards local;
	private final TravelDestinations destinations;
	private final StudioQueries queries;

	StudioScriptController(StudioRepository jobs, Users users, FlowRepository flows,
			StudioProviders providers, StudioReferences references, Optional<LocalStoryboards> local,
			TravelDestinations destinations, StudioQueries queries) {
		this.jobs = jobs;
		this.users = users;
		this.flows = flows;
		this.providers = providers;
		this.references = references;
		this.local = local.orElse(null);
		this.destinations = destinations;
		this.queries = queries;
	}

	@PostMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<Studio.View> script(@PathVariable UUID id, Principal user,
			@Valid @RequestBody Studio.Selection selection, @RequestParam(required = false) String writer) {
		// A stale tab requesting the old template (or omitting the provider) must not incur a charge.
		if (local != null ? !"openai".equals(writer) : writer != null)
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		if (job.status() == null || job.status() == SCRIPT_FAILED) {
			if (local != null) {
				TravelBrief.checkDirection(selection.direction());
				destinations.require(job.prompt());
				if (selection.audioMode() == Studio.AudioMode.VOCAL
						|| (selection.audioMode() == Studio.AudioMode.INSTRUMENTAL && !local.instrumentalAvailable()))
					throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
				if (!queries.openAiAvailable()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			}
			var flow = flows.findByIdAndOwner(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
			// The saved conversation determines the production path, never the submitted flag.
			boolean general = local == null && flow.thread() != null && flow.thread().general();
			if (local == null && !general) destinations.require(job.prompt());
			var selected = selection.savedCard(flow.ideas());
			var route = local == null ? selected.itinerary() : LocalStoryboards.approvedRoute(selected, selection.itinerary());
			var verifiedSelection = new Studio.Selection(selected.id(), selected.title(), selected.hook(),
					selection.audioMode(), route, selection.direction(), general);
			var generator = local == null ? providers.script() : providers.script("openai");
			if (generator == null || !generator.available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
			switch (jobs.requestScript(id, owner, verifiedSelection, local == null ? generator.id() : Studio.LOCAL_OPENAI)) {
				case LIMIT_REACHED -> throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
				case MISSING -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
				default -> {
					// The same project request can be replayed without claiming another daily slot.
				}
			}
			job = queries.load(id, owner);
		}
		return ResponseEntity.accepted().body(queries.view(job));
	}

	@PutMapping(value = "/script", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View editScript(@PathVariable UUID id, Principal user,
			@Valid @RequestBody Studio.ScriptEdit edit) {
		var owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		if (!job.scriptEditable() || !edit.revision().equals(job.scriptRevision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		if (edit.cuts().size() != job.script().cuts().size()) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		var cuts = new ArrayList<Studio.Cut>();
		for (int index = 0; index < edit.cuts().size(); index++) {
			var change = edit.cuts().get(index);
			var saved = job.script().cuts().get(index);
			var place = change.place().strip();
			if (!job.general() && !place.equals(saved.place()) && !place.contains(saved.place())
					&& (change.scene().contains(saved.place()) || change.motion().contains(saved.place()))) {
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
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
		if (local != null && job.selection().audioMode() == Studio.AudioMode.INSTRUMENTAL && !LocalMusic.supports(musicStyle))
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		var script = job.general() ? updated : local == null ? references.resolve(id, updated) : local.resolve(id, updated);
		return save(job, owner, script);
	}

	@PutMapping(value = "/script/order", consumes = MediaType.APPLICATION_JSON_VALUE)
	Studio.View reorderScript(@PathVariable UUID id, Principal user,
			@Valid @RequestBody Studio.ScriptOrder edit) {
		long owner = users.idForSubject(user.getName());
		var job = queries.load(id, owner);
		if (!job.scriptEditable() || !edit.revision().equals(job.scriptRevision())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT);
		}
		Studio.Script script;
		try {
			script = job.script().reorder(edit.order()).clearDisconnectedPhotoReuse();
		} catch (IllegalArgumentException invalid) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		if (script.equals(job.script())) return queries.view(job);
		if (local != null) script = local.resolve(id, script);
		return save(job, owner, script);
	}

	private Studio.View save(Studio.Job job, long owner, Studio.Script script) {
		boolean pendingPhotos = job.needsPhotoWork(script, local != null);
		boolean saved = pendingPhotos ? jobs.updateScriptAndPrepare(job, owner, script) : jobs.updateScript(job, owner, script);
		if (!saved) throw new ResponseStatusException(HttpStatus.CONFLICT);
		return queries.view(job.id(), owner);
	}

	private static String optionalText(String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}
}
