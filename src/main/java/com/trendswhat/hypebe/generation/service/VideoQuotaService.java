package com.trendswhat.hypebe.generation.service;

import com.trendswhat.hypebe.generation.repository.VideoQuota;
import org.springframework.stereotype.Service;

@Service
public class VideoQuotaService {
	private final VideoQuota quota;

	public VideoQuotaService(VideoQuota quota) { this.quota = quota; }

	public record Status(boolean used, String pending) {}

	public Status status(long owner) {
		var state = quota.status(owner);
		return new Status(state.used(), state.pending());
	}
}
