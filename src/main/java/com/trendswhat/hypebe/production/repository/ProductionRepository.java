package com.trendswhat.hypebe.production.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.domain.StudioAudio;
import com.trendswhat.hypebe.editor.domain.StudioTimeline;
import com.trendswhat.hypebe.editor.repository.StudioAudioRepository;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.domain.ProductionWork;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static com.trendswhat.hypebe.production.domain.Production.Phase.*;

@Repository
public class ProductionRepository {
	private final JdbcClient db;
	private final ObjectMapper json;
	private final StudioAudioRepository audio;

	ProductionRepository(JdbcClient db, ObjectMapper json, StudioAudioRepository audio) {
		this.db = db;
		this.json = json;
		this.audio = audio;
	}

	public Optional<Production> find(UUID id, long owner) {
		return db.sql("""
				SELECT s.production FROM flow f LEFT JOIN flow_studio s ON s.flow_id=f.id
				WHERE f.id=? AND f.user_id=? AND f.deleted_at IS NULL
				""").params(id.toString(), owner).query((r, i) -> Optional.ofNullable(r.getString(1))
						.map(raw -> json.readValue(raw, Production.class))).optional()
				.orElseThrow(DomainException::missing);
	}

	public void insert(UUID id, Production p) {
		db.sql("""
				INSERT INTO flow_studio(flow_id,status,selection,script_provider,production,production_due)
				VALUES (?, 'REVIEW', ?, 'promo', ?, CURRENT_TIMESTAMP(6))
				""").params(id.toString(), json.writeValueAsString(p.selection()), json.writeValueAsString(p)).update();
	}

	@Transactional
	public Optional<ProductionWork> claim() {
		var next = db.sql("""
				SELECT s.flow_id, f.user_id, s.production, s.lease_token FROM flow_studio s JOIN flow f ON f.id=s.flow_id
				WHERE s.status='REVIEW' AND s.script_provider='promo' AND s.production IS NOT NULL AND f.deleted_at IS NULL
				  AND s.production_due <= CURRENT_TIMESTAMP(6) AND (s.lease_until IS NULL OR s.lease_until < CURRENT_TIMESTAMP(6))
				ORDER BY s.production_due LIMIT 1 FOR UPDATE SKIP LOCKED
				""").query((r, i) -> new ProductionWork(UUID.fromString(r.getString(1)), r.getLong(2),
						json.readValue(r.getString(3), Production.class), UUID.randomUUID().toString(), r.getString(4) != null)).optional();
		next.ifPresent(work -> db.sql("""
				UPDATE flow_studio SET lease_token=?,lease_until=TIMESTAMPADD(MINUTE, 8, CURRENT_TIMESTAMP(6))
				WHERE flow_id=?
				""").params(work.lease(), work.id().toString()).update());
		return next;
	}

	@Transactional
	public void finish(ProductionWork work) {
		var p = work.state();
		save(work.id(), p, work.lease());
		if (p.phase != COMPLETE) return;
		if (p.score != null) {
			if (!audio.add(work.id(), work.owner(), p.score)) throw DomainException.conflict();
			var clip = new StudioAudio.Clip(UUID.randomUUID(), p.score.id(), 0, 0, StudioTimeline.TOTAL_FRAMES, 32, false, 0, 12, 36);
			audio.save(work.id(), work.owner(), new StudioAudio.Arrangement(0, true, List.of(clip)))
					.orElseThrow(DomainException::conflict);
		}
		db.sql("UPDATE flow_studio SET status='COMPLETE',script=? WHERE flow_id=?")
				.params(json.writeValueAsString(p.script()), work.id().toString()).update();
	}

	public void save(UUID id, Production p, String lease) {
		var previous = p.revision.toString();
		p.revision = UUID.randomUUID();
		boolean queued = p.phase.automatic() && p.error == null;
		int changed = db.sql("""
				UPDATE flow_studio s JOIN flow f ON f.id=s.flow_id
				SET s.production=:snapshot, s.lease_token=NULL, s.lease_until=NULL,
					s.production_due=IF(:queued,TIMESTAMPADD(SECOND, :delay, CURRENT_TIMESTAMP(6)), NULL)
				WHERE s.flow_id=:id AND s.status='REVIEW' AND f.deleted_at IS NULL
				  AND s.lease_token <=> :lease AND s.production->>'$.revision'=:previous
				""").param("snapshot", json.writeValueAsString(p)).param("queued", queued).param("id", id.toString())
				.param("delay", p.phase == POLL_VIDEO ? 4 : 1)
				.param("lease", lease).param("previous", previous).update();
		if (changed != 1) throw DomainException.conflict();
	}
}
