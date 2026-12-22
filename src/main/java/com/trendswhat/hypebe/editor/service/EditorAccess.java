package com.trendswhat.hypebe.editor.service;

import java.util.UUID;

import com.trendswhat.hypebe.common.DomainException;
import com.trendswhat.hypebe.editor.repository.EditRequestUsage;
import com.trendswhat.hypebe.production.domain.Production;
import com.trendswhat.hypebe.production.repository.ProductionRepository;
import com.trendswhat.hypebe.studio.domain.Studio;
import com.trendswhat.hypebe.studio.repository.StudioRepository;
import org.springframework.stereotype.Service;

@Service
public class EditorAccess {
	private final ProductionRepository productions;
	private final StudioRepository jobs;
	private final EditRequestUsage usage;

	public EditorAccess(ProductionRepository productions, StudioRepository jobs, EditRequestUsage usage) {
		this.productions = productions;
		this.jobs = jobs;
		this.usage = usage;
	}

	public void requireProduction(UUID id, long owner) {
		var project = productions.find(id, owner).orElseThrow(DomainException::missing);
		if (project.phase != Production.Phase.COMPLETE) throw DomainException.conflict();
	}

	public void requireJob(UUID id, long owner) {
		var job = jobs.find(id, owner).orElseThrow(DomainException::missing);
		if (job.status() != Studio.Status.COMPLETE) throw DomainException.conflict();
	}

	public int remaining(long owner) { return usage.remaining(owner); }
	public void reserve(long owner, UUID requestId) { usage.reserve(owner, requestId); }
}
