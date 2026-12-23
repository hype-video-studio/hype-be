package com.trendswhat.hypebe.production.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.repository.StudioAudioRepository;
import com.trendswhat.hypebe.generation.repository.VideoQuota;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.domain.ProductionChanged;
import com.trendswhat.hypebe.production.domain.ProductionWork;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static com.trendswhat.hypebe.production.domain.Production.Phase.*;

@Repository
public class ProductionRepository {
	private final VideoQuota quota;
	private final ProductionMapper db;
	private final ObjectMapper json;
	private final StudioAudioRepository audio;

	private final ApplicationEventPublisher events;

	ProductionRepository(ProductionMapper db, ObjectMapper json, StudioAudioRepository audio, ApplicationEventPublisher events, VideoQuota quota) {
		this.quota = quota;
		this.events = events;
		this.db = db;
		this.json = json;
		this.audio = audio;
	}

	public Optional<Production> find(UUID id, long owner) {
		return db.find(id.toString(), owner).map(r -> Optional.ofNullable(r.production())
						.map(raw -> json.readValue(raw, Production.class)))
				.orElseThrow(DomainException::missing);
	}

	public void insert(UUID id, Production p) {
		db.insert(id.toString(), json.writeValueAsString(p.selection()), json.writeValueAsString(p));
		events.publishEvent(new ProductionChanged(id, true));
	}

	@Transactional
	public Optional<ProductionWork> claim() {
		var next = db.claim().map(r -> new ProductionWork(UUID.fromString(r.flowId()), r.userId(),
						json.readValue(r.production(), Production.class), UUID.randomUUID().toString(), r.leaseToken() != null));
		if (next.isEmpty()) return next;
		var work = next.get();
		var p = work.state();
		if (p.parallel != null) {
			int slot = p.parallel.next();
			var task = p.parallel.tasks[slot];
			boolean expired = task.lease != null;
			task.lease = work.lease();
			task.due = System.currentTimeMillis() + 480_000;
			write(work.id(), p, null, false);
			return Optional.of(p.parallel.prepare(work.id(), work.owner(), p, slot, expired));
		}
		db.acquireLease(work.lease(), work.id().toString());
		return next;
	}

	@Transactional
	public void finish(ProductionWork work) {
		var p = work.state();
		if (work.slot() >= 0) {
			// Match command lock order before merging concurrent cut and music results.
			db.lockFlow(work.id().toString()).orElseThrow(DomainException::conflict);
			var latest = db.lockProduction(work.id().toString()).map(raw -> json.readValue(raw, Production.class)).orElseThrow(DomainException::conflict);
			if (latest.parallel == null) throw DomainException.conflict();
			var phase = latest.phase;
			int index = latest.index;
			var error = latest.error;
			var taskPhase = latest.parallel.tasks[work.slot()].phase;
			latest.parallel.merge(latest, work);
			if (latest.error != null) quota.release(work.owner(), work.id());
			if (work.state().phase != taskPhase || work.state().error != null)
				events.publishEvent(new ProductionChanged(work.id(), false));
			write(work.id(), latest, null, phase != latest.phase || index != latest.index || !java.util.Objects.equals(error, latest.error));
			return;
		}
		save(work.id(), p, work.lease());
		if (p.error != null) quota.release(work.owner(), work.id());
		if (p.phase != COMPLETE) return;
		quota.complete(work.owner(), work.id());
		if (p.score != null) {
			if (!audio.add(work.id(), work.owner(), p.score)) throw DomainException.conflict();
			var clip = new StudioAudio.Clip(UUID.randomUUID(), p.score.id(), 0, 0, StudioTimeline.TOTAL_FRAMES, 32, false, 0, 12, 36);
			audio.save(work.id(), work.owner(), new StudioAudio.Arrangement(0, true, List.of(clip)))
					.orElseThrow(DomainException::conflict);
		}
		db.finish(json.writeValueAsString(p.script()), work.id().toString());
	}

	public void save(UUID id, Production p, String lease) {
		write(id, p, lease, true);
		events.publishEvent(new ProductionChanged(id, lease == null && p.deadline() == 0));
	}

	private void write(UUID id, Production p, String lease, boolean revise) {
		var previous = p.revision.toString();
		if (revise) p.revision = UUID.randomUUID();
		long due = p.deadline();
		boolean queued = due != Long.MAX_VALUE;
		int changed = db.write(
				json.writeValueAsString(p),
				queued,
				id.toString(),
				queued ? Math.max(0, due - System.currentTimeMillis()) * 1000 : 0,
				lease,
				previous);
		if (changed != 1) throw DomainException.conflict();
	}
}
