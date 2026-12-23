package com.trendswhat.hypebe.generation.repository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class VideoQuota {
	private final VideoQuotaMapper db;
	private final Clock clock;

	@Autowired
	public VideoQuota(VideoQuotaMapper db) { this(db, Clock.systemUTC()); }

	VideoQuota(VideoQuotaMapper db, Clock clock) {
		this.db = db;
		this.clock = clock.withZone(ZoneId.of("Asia/Seoul"));
	}

	public record State(boolean used, String pending) {
		void requireAvailable(UUID token) {
			if (used || (pending != null && !pending.equals(token.toString()))) throw DomainException.limitReached();
		}
	}

	private State read(long owner, boolean lock) {
		var row = db.read(owner, lock);
		return row.isAdmin() ? new State(false, null) :
				new State(LocalDate.now(clock).equals(row.videoCompletedOn()),
						row.pending());
	}

	public State status(long owner) { return read(owner, false); }

	// Durable queue entries survive restarts. In-memory renders need a crash recovery deadline.
	@Transactional
	public void reserve(long owner, UUID token, boolean transientRender) {
		read(owner, true).requireAvailable(token);
		db.reserve(token.toString(), transientRender, owner);
	}

	public void release(long owner, UUID token) {
		db.release(owner, token.toString());
	}

	@Transactional
	public void complete(long owner, UUID token) {
		read(owner, true).requireAvailable(token);
		db.complete(LocalDate.now(clock), owner);
	}
}
