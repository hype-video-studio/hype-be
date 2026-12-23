package com.trendswhat.hypebe.generation.repository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class VideoQuota {
	private final JdbcClient db;
	private final Clock clock;

	@Autowired
	public VideoQuota(JdbcClient db) { this(db, Clock.systemUTC()); }

	VideoQuota(JdbcClient db, Clock clock) {
		this.db = db;
		this.clock = clock.withZone(ZoneId.of("Asia/Seoul"));
	}

	public record State(boolean used, String pending) {
		void requireAvailable(UUID token) {
			if (used || (pending != null && !pending.equals(token.toString()))) throw DomainException.limitReached();
		}
	}

	private State read(long owner, boolean lock) {
		return db.sql("""
				SELECT is_admin, video_completed_on,
				       IF(video_lease_until <= UTC_TIMESTAMP(6), NULL, pending_video) AS pending
				FROM users WHERE id = ?
				""" + (lock ? " FOR UPDATE" : "")).param(owner).query((row, i) ->
				row.getBoolean("is_admin") ? new State(false, null) :
				new State(LocalDate.now(clock).equals(row.getObject("video_completed_on", LocalDate.class)),
						row.getString("pending"))).single();
	}

	public State status(long owner) { return read(owner, false); }

	// Durable queue entries survive restarts. In-memory renders need a crash recovery deadline.
	@Transactional
	public void reserve(long owner, UUID token, boolean transientRender) {
		read(owner, true).requireAvailable(token);
		db.sql("""
				UPDATE users SET pending_video = ?,
				 video_lease_until = IF(?, TIMESTAMPADD(HOUR, 6, UTC_TIMESTAMP(6)), NULL)
				WHERE id = ? AND is_admin = 0
				""").params(token.toString(), transientRender, owner).update();
	}

	public void release(long owner, UUID token) {
		db.sql("UPDATE users SET pending_video = NULL, video_lease_until = NULL WHERE id = ? AND pending_video = ?")
				.params(owner, token.toString()).update();
	}

	@Transactional
	public void complete(long owner, UUID token) {
		read(owner, true).requireAvailable(token);
		db.sql("""
				UPDATE users SET video_completed_on = ?, pending_video = NULL, video_lease_until = NULL
				WHERE id = ? AND is_admin = 0
				""").params(LocalDate.now(clock), owner).update();
	}
}
