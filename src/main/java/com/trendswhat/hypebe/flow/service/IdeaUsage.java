package com.trendswhat.hypebe.flow.service;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.flow.repository.IdeaUsageRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdeaUsage {
	// Match the existing daily storyboard allowance without using up a script slot.
	private static final int DAILY_LIMIT = 20;
	private final IdeaUsageRepository usage;

	IdeaUsage(IdeaUsageRepository usage) { this.usage = usage; }

	// If the upstream times out, the provider may already have billed this attempt.
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void reserve(long owner) {
		if (!usage.reserve(owner, DAILY_LIMIT))
			throw DomainException.limitReached();
	}
}
