package com.trendswhat.hypebe.generation.repository;

import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoQuotaTest {
	private final JdbcClient db = mock(JdbcClient.class);
	private final ResultSet row = mock(ResultSet.class);

	@SuppressWarnings("unchecked")
	private VideoQuota quota(String instant) throws Exception {
		var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
		when(db.sql(anyString())).thenReturn(statement);
		JdbcClient.MappedQuerySpec<VideoQuota.State> query = mock(JdbcClient.MappedQuerySpec.class);
		when(statement.query(any(RowMapper.class))).thenAnswer(call -> {
			RowMapper<VideoQuota.State> mapper = call.getArgument(0);
			var state = mapper.mapRow(row, 0);
			when(query.single()).thenReturn(state);
			return query;
		});
		return new VideoQuota(db, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
	}

	@Test void resetsAtKoreanMidnight() throws Exception {
		when(row.getObject("video_completed_on", LocalDate.class)).thenReturn(LocalDate.of(2026, 12, 23));
		var before = quota("2026-12-23T14:59:59Z");
		assertTrue(before.status(1).used());
		var failure = assertThrows(DomainException.class, () -> before.reserve(1, UUID.randomUUID(), false));
		assertEquals(DomainException.Reason.LIMIT_REACHED, failure.reason());
		assertFalse(quota("2026-12-23T15:00:00Z").status(1).used());
	}

	@Test void onlyThePendingJobMayContinueAndAdminsAreExempt() throws Exception {
		var token = UUID.randomUUID();
		when(row.getString("pending")).thenReturn(token.toString());
		var quota = quota("2026-12-23T14:00:00Z");
		quota.reserve(1, token, false);
		assertThrows(DomainException.class, () -> quota.reserve(1, UUID.randomUUID(), true));
		when(row.getBoolean("is_admin")).thenReturn(true);
		when(row.getObject("video_completed_on", LocalDate.class)).thenReturn(LocalDate.of(2026, 12, 23));
		assertEquals(new VideoQuota.State(false, null), quota.status(1));
		quota.reserve(1, UUID.randomUUID(), false);
	}
}
