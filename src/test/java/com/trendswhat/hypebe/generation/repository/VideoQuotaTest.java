package com.trendswhat.hypebe.generation.repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoQuotaTest {
	private final VideoQuotaMapper db = mock(VideoQuotaMapper.class);
	private VideoQuota quota(String instant) {
		return new VideoQuota(db, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
	}

	@Test void resetsAtKoreanMidnight() {
		when(db.read(eq(1L), anyBoolean())).thenReturn(new VideoQuotaMapper.ReadRow(false, LocalDate.of(2026, 12, 23), null));
		var before = quota("2026-12-23T14:59:59Z");
		assertTrue(before.status(1).used());
		var failure = assertThrows(DomainException.class, () -> before.reserve(1, UUID.randomUUID(), false));
		assertEquals(DomainException.Reason.LIMIT_REACHED, failure.reason());
		assertFalse(quota("2026-12-23T15:00:00Z").status(1).used());
	}

	@Test void onlyThePendingJobMayContinueAndAdminsAreExempt() {
		var token = UUID.randomUUID();
		when(db.read(eq(1L), anyBoolean())).thenReturn(new VideoQuotaMapper.ReadRow(false, null, token.toString()));
		var quota = quota("2026-12-23T14:00:00Z");
		quota.reserve(1, token, false);
		assertThrows(DomainException.class, () -> quota.reserve(1, UUID.randomUUID(), true));
		when(db.read(eq(1L), anyBoolean())).thenReturn(new VideoQuotaMapper.ReadRow(true, LocalDate.of(2026, 12, 23), token.toString()));
		assertEquals(new VideoQuota.State(false, null), quota.status(1));
		quota.reserve(1, UUID.randomUUID(), false);
	}
}
